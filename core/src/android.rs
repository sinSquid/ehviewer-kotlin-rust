use jni::{
    JNIEnv,
    objects::{JObject, JString},
    sys::jstring,
};

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_ehviewer_nativeclient_NativeCore_interfaceVersion(
    _: JNIEnv,
    _: JObject,
) -> i32 {
    crate::VERSION
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_ehviewer_nativeclient_NativeCore_request(
    mut env: JNIEnv,
    _: JObject,
    request: JString,
) -> jstring {
    let Ok(input) = env.get_string(&request) else {
        return std::ptr::null_mut();
    };
    let result = std::panic::catch_unwind(|| crate::gallery::request(&input.to_string_lossy()))
        .unwrap_or_else(|_| serde_json::json!({"error":"internal"}));
    env.new_string(result.to_string())
        .map(JString::into_raw)
        .unwrap_or(std::ptr::null_mut())
}
