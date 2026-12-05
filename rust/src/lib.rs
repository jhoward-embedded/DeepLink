use rand::Rng;
use std::sync::{Arc, Mutex};

uniffi::setup_scaffolding!();

#[derive(uniffi::Record)]
pub struct SearchConfig {
    pub typing_min_ms: u32,
    pub typing_max_ms: u32,
    pub between_min_ms: u32,
    pub between_max_ms: u32,
}

#[derive(uniffi::Enum)]
pub enum Step {
    TypeChar { prefix: String, delay_ms: u32 },
    Submit,
    WaitForResults { timeout_ms: u32 },
    Wait { ms: u32 },
    Done,
}

#[derive(Clone)]
enum State {
    Typing { query_idx: usize, char_idx: usize },
    Submitted { query_idx: usize },
    Between { query_idx: usize },
    Finished,
}

#[derive(uniffi::Object)]
pub struct Engine {
    cfg: SearchConfig,
    queries: Vec<String>,
    state: Mutex<State>,
}

fn rand_range(rng: &mut impl Rng, min: u32, max: u32) -> u32 {
    if max <= min {
        min
    } else {
        rng.gen_range(min..=max)
    }
}

#[uniffi::export]
impl Engine {
    #[uniffi::constructor]
    pub fn new(cfg: SearchConfig, queries: Vec<String>) -> Arc<Self> {
        Arc::new(Self {
            cfg,
            queries,
            state: Mutex::new(State::Typing {
                query_idx: 0,
                char_idx: 0,
            }),
        })
    }

    /// Advances the state machine. Kotlin executes whatever comes back.
    pub fn next_step(&self) -> Step {
        let mut rng = rand::thread_rng();
        let mut st = self.state.lock().unwrap();

        match st.clone() {
            State::Typing {
                query_idx,
                char_idx,
            } => {
                if query_idx >= self.queries.len() {
                    *st = State::Finished;
                    return Step::Done;
                }
                let chars: Vec<char> = self.queries[query_idx].chars().collect();
                if char_idx >= chars.len() {
                    *st = State::Submitted { query_idx };
                    return Step::Submit;
                }
                let prefix: String = chars[..=char_idx].iter().collect();
                let mut d = rand_range(&mut rng, self.cfg.typing_min_ms, self.cfg.typing_max_ms);
                // Small pause at word boundaries for a more human rhythm.
                if chars[char_idx] == ' ' {
                    d += 120;
                }
                *st = State::Typing {
                    query_idx,
                    char_idx: char_idx + 1,
                };
                Step::TypeChar {
                    prefix,
                    delay_ms: d,
                }
            }
            State::Submitted { query_idx } => {
                *st = State::Between { query_idx };
                Step::WaitForResults { timeout_ms: 15_000 }
            }
            State::Between { query_idx } => {
                if query_idx + 1 >= self.queries.len() {
                    *st = State::Finished;
                    return Step::Done;
                }
                let d = rand_range(&mut rng, self.cfg.between_min_ms, self.cfg.between_max_ms);
                *st = State::Typing {
                    query_idx: query_idx + 1,
                    char_idx: 0,
                };
                Step::Wait { ms: d }
            }
            State::Finished => Step::Done,
        }
    }
}