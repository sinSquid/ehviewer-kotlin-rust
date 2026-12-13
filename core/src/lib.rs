mod catalog;
#[cfg(test)]
pub mod reader;
pub mod gallery;
pub mod storage;

#[cfg(target_os = "android")]
mod android;

pub const VERSION: i32 = 2;
