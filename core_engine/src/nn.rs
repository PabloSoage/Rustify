// core_engine/src/nn.rs
//
//! Running the two small neural networks Rustify has, on the CPU and in Rust: [`crate::feel`]'s, which is part
//! of the core, and [`crate::voice`]'s, downloaded the first time somebody sings.

use std::sync::Arc;

use rten::{ModelOptions, NodeId, RunOptions, ThreadPool, ValueOrView};
use rten_tensor::prelude::*;
use rten_tensor::NdTensor;

/// A loaded network and the threads it runs on.
pub struct Net {
    model: rten::Model,
    options: RunOptions,
    input: NodeId,
    outputs: Vec<NodeId>,
}

/// What went wrong, for the log: nothing here is for a user to fix.
#[derive(Debug, Clone, PartialEq)]
pub struct NetError(pub String);

impl std::fmt::Display for NetError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "network: {}", self.0)
    }
}
impl std::error::Error for NetError {}

fn failed(e: impl std::fmt::Display) -> NetError {
    NetError(e.to_string())
}

impl Net {
    pub fn from_static(bytes: &'static [u8], threads: usize) -> Result<Net, NetError> {
        Net::of(options().load_static_slice(bytes).map_err(failed)?, threads)
    }

    pub fn from_bytes(bytes: Vec<u8>, threads: usize) -> Result<Net, NetError> {
        Net::of(options().load(bytes).map_err(failed)?, threads)
    }

    fn of(model: rten::Model, threads: usize) -> Result<Net, NetError> {
        let input = *model.input_ids().first().ok_or_else(|| failed("no input"))?;
        let outputs = model.output_ids().to_vec();
        let pool = ThreadPool::with_num_threads(threads.max(1));
        Ok(Net { model, options: RunOptions::default().with_thread_pool(Some(Arc::new(pool))), input, outputs })
    }

    /// Runs over one four-dimensional input and answers every output, flat.
    pub fn run(&self, shape: [usize; 4], data: Vec<f32>) -> Result<Vec<Vec<f32>>, NetError> {
        let input = NdTensor::try_from_data(shape, data).map_err(|e| failed(format!("{e:?}")))?;
        let inputs = vec![(self.input, ValueOrView::from(input.view()))];
        let outputs = self.model.run(inputs, &self.outputs, Some(self.options.clone())).map_err(failed)?;
        outputs
            .into_iter()
            .map(|o| {
                let o: rten_tensor::Tensor<f32> = o.try_into().map_err(|e| failed(format!("{e:?}")))?;
                Ok(o.to_vec())
            })
            .collect()
    }
}

/// Only the operators our networks have: the rest of the library stays out of the binary.
fn options() -> ModelOptions {
    ModelOptions::with_ops(rten::op_registry!(
        Add, BatchNormalization, Cast, Concat, ConstantOfShape, Conv, ConvTranspose, Div, Erf, Expand, Flatten, LSTM, MatMul, Mul, Pad, Pow,
        ReduceMax, ReduceMean, Relu, Reshape, Shape, Sigmoid, Slice, Split, Sqrt, Sub, Tile, Transpose, Unsqueeze, Squeeze
    ))
}

/// Threads worth giving to something that runs behind the music: the cores but two, four at most. More of
/// them on a phone are its slow cores, which the fast ones then wait for.
pub fn spare_threads() -> usize {
    std::thread::available_parallelism().map_or(2, |n| n.get()).saturating_sub(2).clamp(1, 4)
}
