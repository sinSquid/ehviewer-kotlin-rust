pub mod reader;

#[cfg(target_os = "android")]
mod android;

/// Version of the interface used by the Android application.
pub fn interface_version() -> i32 {
    1
}

#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_jasmine_nativeclient_NativeCore_interfaceVersion(
    _env: *mut std::ffi::c_void,
    _receiver: *mut std::ffi::c_void,
) -> i32 {
    interface_version()
}

#[cfg(test)]
mod tests {
    #[test]
    fn exposes_the_initial_android_interface() {
        assert_eq!(super::interface_version(), 1);
    }
}
