// core_engine/src/pieces.rs
//
// A file somewhere else read as if it were here, by the blocks that are looked at: a song's tags without the song.
// Its reads wait for the network, so never from an async task: from `spawn_blocking`.

use std::collections::HashMap;
use std::io::{Read, Seek, SeekFrom};

use crate::env::{Env, HttpRequest, HttpResponse};

/// What is asked for at a time: a round trip costs more than the bytes.
const BLOCK: u64 = 128 * 1024;
/// A tag with its cover is seldom more; past it the file goes without.
const MOST_READ: u64 = 24 * 1024 * 1024;
const WITHIN_MS: u64 = 60_000;

/// A song there as a file here, of which only the blocks somebody looks at are brought.
pub struct Pieces<E: Env> {
    ask: HttpRequest,
    /// 0 while it is not known.
    size: u64,
    at: u64,
    blocks: HashMap<u64, Vec<u8>>,
    brought: u64,
    /// The server gives no pieces: it all came at once.
    whole: Option<Vec<u8>>,
    env: std::marker::PhantomData<fn() -> E>,
}

impl<E: Env> Pieces<E> {
    /// `size` is 0 while it is not known.
    pub fn new(ask: HttpRequest, size: u64) -> Self {
        Self { ask, size, at: 0, blocks: HashMap::new(), brought: 0, whole: None, env: std::marker::PhantomData }
    }

    fn bring(&mut self, block: u64) -> std::io::Result<()> {
        if self.whole.is_some() || self.blocks.contains_key(&block) {
            return Ok(());
        }
        if self.brought > MOST_READ {
            return Err(std::io::Error::other("its tags are too far in"));
        }
        let from = block * BLOCK;
        let ask = self.ask.clone().header("Range", format!("bytes={from}-{}", from + BLOCK - 1)).timeout_ms(WITHIN_MS);
        let answer: HttpResponse = crate::get_runtime().block_on(E::fetch(ask)).map_err(std::io::Error::other)?;
        match answer.status {
            206 => {
                if let Some(all) = answer.header("Content-Range").and_then(|r| r.rsplit('/').next()?.trim().parse().ok()) {
                    self.size = all;
                }
                self.brought += answer.body.len() as u64;
                self.blocks.insert(block, answer.body);
            }
            200 => {
                self.size = answer.body.len() as u64;
                self.whole = Some(answer.body);
            }
            416 => drop(self.blocks.insert(block, Vec::new())),
            status => return Err(std::io::Error::other(format!("HTTP {status}"))),
        }
        Ok(())
    }
}

impl<E: Env> Read for Pieces<E> {
    fn read(&mut self, to: &mut [u8]) -> std::io::Result<usize> {
        if to.is_empty() || (self.size > 0 && self.at >= self.size) {
            return Ok(0);
        }
        let block = self.at / BLOCK;
        self.bring(block)?;
        let here = match &self.whole {
            Some(whole) => whole.get(self.at as usize..),
            None => self.blocks.get(&block).and_then(|b| b.get((self.at % BLOCK) as usize..)),
        }
        .unwrap_or_default();
        let n = here.len().min(to.len());
        to[..n].copy_from_slice(&here[..n]);
        self.at += n as u64;
        Ok(n)
    }
}

impl<E: Env> Seek for Pieces<E> {
    fn seek(&mut self, to: SeekFrom) -> std::io::Result<u64> {
        let at = match to {
            SeekFrom::Start(at) => Some(at),
            SeekFrom::Current(by) => self.at.checked_add_signed(by),
            SeekFrom::End(by) => {
                if self.size == 0 {
                    self.bring(0)?;
                }
                self.size.checked_add_signed(by)
            }
        };
        self.at = at.ok_or_else(|| std::io::Error::from(std::io::ErrorKind::InvalidInput))?;
        Ok(self.at)
    }
}
