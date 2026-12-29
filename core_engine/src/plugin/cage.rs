// core_engine/src/plugin/cage.rs
//
// Where a plugin runs. It has its own memory, with a ceiling, and a number of steps, after which it stops. It has no
// files, no clock to measure with, nothing of the person's, and one thing to ask for: an address, of the hosts it
// declared and the person accepted. That request is the core's, checked like any other third party's.

use super::{AddonError, Manifest};
use crate::addon::transport::careful;
use crate::env::{Env, HttpRequest, LogLevel, Method};
use base64::Engine as _;
use serde::Deserialize;
use serde_json::json;
use wasmi::{Caller, Config, Engine, Extern, Func, Instance, Linker, Memory, Module, ResumableCall, Store, StoreLimits, StoreLimitsBuilder, Val};

/// What it may do in one question, whatever the machine: some seconds on an old phone.
pub const STEPS: u64 = 1_000_000_000;
/// And in one picture of a visualiser, of which there are thirty a second.
pub const STEPS_A_FRAME: u64 = 40_000_000;
const MEMORY: usize = 32 << 20;
const ANSWER: usize = 4 << 20;
const FETCHES: usize = 8;
const FETCH_MS: u64 = 10_000;

struct Inside {
    limits: StoreLimits,
    id: String,
    logged: usize,
}

/// The plugin has stopped at `fetch` and waits for the answer to what is at these bytes.
#[derive(Debug, Clone, Copy)]
struct Wants(u32, u32);

impl std::fmt::Display for Wants {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("an address was asked for where there is none to be had")
    }
}

impl wasmi::errors::HostError for Wants {}

#[derive(Deserialize)]
struct Asked {
    url: String,
    #[serde(default)]
    method: String,
    #[serde(default)]
    headers: std::collections::BTreeMap<String, String>,
    #[serde(default)]
    body: Option<String>,
    /// The answer's body in base64, for what is not text.
    #[serde(default)]
    bytes: bool,
}

pub struct Cage {
    store: Store<Inside>,
    instance: Instance,
    memory: Memory,
    manifest: Manifest,
}

fn broke(e: impl std::fmt::Display) -> AddonError {
    AddonError::Protocol(e.to_string())
}

pub(super) fn module(wasm: &[u8]) -> Result<Module, AddonError> {
    let mut config = Config::default();
    config.consume_fuel(true).set_max_recursion_depth(1_000);
    Module::new(&Engine::new(&config), wasm).map_err(|e| AddonError::InvalidManifest(e.to_string()))
}

impl Cage {
    pub fn new<E: Env>(wasm: &[u8], manifest: Manifest) -> Result<Cage, AddonError> {
        let module = module(wasm)?;
        let limits = StoreLimitsBuilder::new().memory_size(MEMORY).table_elements(100_000).instances(1).memories(1).tables(8).trap_on_grow_failure(false).build();
        let mut store = Store::new(module.engine(), Inside { limits, id: manifest.id.clone(), logged: 0 });
        store.limiter(|inside| &mut inside.limits);
        store.set_fuel(STEPS_A_FRAME).map_err(broke)?;
        let mut linker = Linker::new(module.engine());
        linker
            .func_wrap("rustify", "fetch", |at: u32, len: u32| -> Result<i64, wasmi::Error> { Err(wasmi::Error::host(Wants(at, len))) })
            .map_err(broke)?
            .func_wrap("rustify", "log", |mut caller: Caller<'_, Inside>, at: u32, len: u32| {
                let Some(memory) = caller.get_export("memory").and_then(Extern::into_memory) else { return };
                let text = memory.data(&caller).get(at as usize..).and_then(|m| m.get(..(len as usize).min(500))).map(|b| String::from_utf8_lossy(b).into_owned());
                let inside = caller.data_mut();
                inside.logged += 1;
                if let Some(text) = text.filter(|_| inside.logged <= 200) {
                    E::log(LogLevel::Debug, "Plugin", &format!("{}: {text}", inside.id));
                }
            })
            .map_err(broke)?;
        let instance = linker.instantiate_and_start(&mut store, &module).map_err(broke)?;
        let memory = instance.get_memory(&store, "memory").ok_or_else(|| broke("it exports no memory"))?;
        Ok(Cage { store, instance, memory, manifest })
    }

    pub fn manifest(&self) -> &Manifest {
        &self.manifest
    }

    fn read(&self, at: u32, len: u32) -> Result<Vec<u8>, AddonError> {
        if len as usize > ANSWER {
            return Err(broke("answer too large"));
        }
        self.memory.data(&self.store).get(at as usize..).and_then(|m| m.get(..len as usize)).map(<[u8]>::to_vec).ok_or_else(|| broke("it pointed outside its memory"))
    }

    /// Puts `bytes` where the plugin says; the place and the length, as it hands them back.
    fn give(&mut self, bytes: &[u8]) -> Result<(u32, u32), AddonError> {
        let len = bytes.len() as u32;
        let alloc = self.instance.get_typed_func::<u32, u32>(&self.store, "alloc").map_err(broke)?;
        let at = alloc.call(&mut self.store, len).map_err(broke)?;
        self.memory.write(&mut self.store, at as usize, bytes).map_err(broke)?;
        Ok((at, len))
    }

    /// Calls `name` with `input` and gives what it answers; `None` for nothing. With `steps` at most.
    pub async fn call<E: Env>(&mut self, name: &str, input: &[u8], steps: u64) -> Result<Option<Vec<u8>>, AddonError> {
        self.store.set_fuel(steps).map_err(broke)?;
        let func: Func = self.instance.get_func(&self.store, name).ok_or_else(|| broke(format!("it has no `{name}`")))?;
        let (at, len) = self.give(input)?;
        let mut out = [Val::I64(0)];
        let mut fetches = 0;
        let mut going = func.call_resumable(&mut self.store, &[Val::I32(at as i32), Val::I32(len as i32)], &mut out).map_err(broke)?;
        loop {
            going = match going {
                ResumableCall::Finished => break,
                ResumableCall::OutOfFuel(_) => return Err(broke("it took too long")),
                ResumableCall::HostTrap(stopped) => {
                    let Some(&Wants(at, len)) = stopped.host_error().downcast_ref::<Wants>() else { return Err(broke("it broke")) };
                    fetches += 1;
                    if fetches > FETCHES {
                        return Err(AddonError::Refused("it asked for too many addresses".into()));
                    }
                    let asked = self.read(at, len)?;
                    // A refusal is told too, so what is wrong can be read in the plugin's own log.
                    let answer = match self.fetch::<E>(&asked).await {
                        Ok(answer) => answer,
                        Err(why) => json!({ "status": 0, "error": why.to_string() }),
                    };
                    let (at, len) = self.give(answer.to_string().as_bytes())?;
                    stopped.resume(&mut self.store, &[Val::I64(packed(at, len))], &mut out).map_err(broke)?
                }
            };
        }
        let answer = out[0].i64().ok_or_else(|| broke("it answered something else"))? as u64;
        match ((answer >> 32) as u32, answer as u32) {
            (_, 0) => Ok(None),
            (at, len) => self.read(at, len).map(Some),
        }
    }

    async fn fetch<E: Env>(&self, asked: &[u8]) -> Result<serde_json::Value, AddonError> {
        let asked: Asked = serde_json::from_slice(asked).map_err(broke)?;
        let method = match asked.method.to_ascii_uppercase().as_str() {
            "" | "GET" => Method::Get,
            "POST" => Method::Post,
            other => return Err(AddonError::Refused(format!("{other} is not GET or POST"))),
        };
        let mut request = HttpRequest::new(method, asked.url).timeout_ms(FETCH_MS);
        // Which host it speaks to is the address's to say, and how long the body is ours.
        request.headers = asked.headers.into_iter().filter(|(name, _)| !["host", "content-length", "transfer-encoding", "connection"].contains(&name.to_ascii_lowercase().as_str())).collect();
        request.body = asked.body.map(String::into_bytes);
        let (status, body) = careful::<E>(request, ANSWER / 2, |url, _| self.manifest.lets(url)).await?;
        let body = if asked.bytes { base64::engine::general_purpose::STANDARD.encode(body) } else { String::from_utf8_lossy(&body).into_owned() };
        Ok(json!({ "status": status, "body": body }))
    }
}

fn packed(at: u32, len: u32) -> i64 {
    ((u64::from(at) << 32) | u64::from(len)) as i64
}
