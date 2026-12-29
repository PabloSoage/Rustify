// core_engine/src/engine/overheard.rs
//
// A streamed song is listened to (`crate::insight`) while it plays: the blocks the player decodes anyway go to a
// thread of their own, so nothing is fetched twice and nothing waits for it. Played whole, what was heard is
// kept; moved about in or left halfway, it is not.

use std::sync::mpsc::{channel, Sender};

use super::{Event, Token};
use crate::env::Env;
use crate::insight::{self, Listener};

enum Heard {
    Block { samples: Vec<f32>, rate: u32, channels: usize },
    End,
}

/// Dropped before [`Overheard::end`], the song is given up.
pub(super) struct Overheard(Sender<Heard>);

impl Overheard {
    pub fn new<E: Env + 'static>(token: Token, track_id: String, events: Sender<Event>) -> Option<Overheard> {
        let (tx, rx) = channel();
        let listening = move || {
            let rt = crate::get_runtime();
            if rt.block_on(insight::known::<E>(&track_id)).is_some_and(|k| k.is_whole()) {
                return;
            }
            let mut listener: Option<(Listener, u32, usize)> = None;
            for heard in rx {
                match heard {
                    Heard::Block { samples, rate, channels } => {
                        let (listener, r, c) = listener.get_or_insert_with(|| (Listener::new(rate, channels), rate, channels));
                        if (*r, *c) != (rate, channels) {
                            return;
                        }
                        listener.push(&samples);
                    }
                    Heard::End => {
                        let Some(heard) = listener.and_then(|l| l.0.finish(rt.block_on(insight::told_meter::<E>(&track_id)))) else { return };
                        if rt.block_on(insight::keep::<E>(&track_id, &heard)).is_ok() {
                            let _ = events.send(Event::Heard { token });
                        }
                        return;
                    }
                }
            }
        };
        std::thread::Builder::new().name("rustify-overhear".into()).spawn(listening).ok()?;
        Some(Overheard(tx))
    }

    pub fn push(&self, samples: &[f32], rate: u32, channels: usize) {
        let _ = self.0.send(Heard::Block { samples: samples.to_vec(), rate, channels });
    }

    pub fn end(self) {
        let _ = self.0.send(Heard::End);
    }
}
