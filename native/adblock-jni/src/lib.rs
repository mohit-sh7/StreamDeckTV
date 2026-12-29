// JNI wrapper around brave/adblock-rust (v0.13.9, MPL-2.0).
// Built with cargo-ndk for armeabi-v7a, arm64-v8a, x86, and x86_64 with 16 KB ELF page alignment.

use adblock::engine::Engine;
use adblock::lists::ParseOptions;
use adblock::request::Request;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::sync::Mutex;

struct NativeEngine {
    engine: Mutex<Engine>,
}

fn get_string(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s)
        .map(|js| js.into())
        .unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_com_streamtv_browser_browser_AdBlockNativeBridge_nativeCreateFromRules(
    mut env: JNIEnv,
    _class: JClass,
    rules_text: JString,
) -> jlong {
    let rules = get_string(&mut env, &rules_text);
    let lines: Vec<String> = rules.lines().map(|l| l.to_string()).collect();
    let engine = Engine::from_rules(&lines, ParseOptions::default());
    Box::into_raw(Box::new(NativeEngine {
        engine: Mutex::new(engine),
    })) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_streamtv_browser_browser_AdBlockNativeBridge_nativeDeserialize(
    env: JNIEnv,
    _class: JClass,
    bytes: JByteArray,
) -> jlong {
    let data = match env.convert_byte_array(bytes) {
        Ok(d) => d,
        Err(_) => return 0,
    };
    let mut engine = Engine::default();
    if engine.deserialize(&data).is_ok() {
        Box::into_raw(Box::new(NativeEngine {
            engine: Mutex::new(engine),
        })) as jlong
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_streamtv_browser_browser_AdBlockNativeBridge_nativeSerialize(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jbyteArray {
    if handle == 0 {
        return std::ptr::null_mut();
    }
    let wrapper = unsafe { &*(handle as *const NativeEngine) };
    let data = match wrapper.engine.lock() {
        Ok(engine) => engine.serialize(),
        Err(_) => return std::ptr::null_mut(),
    };
    env.byte_array_from_slice(&data)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_streamtv_browser_browser_AdBlockNativeBridge_nativeCheckUrl(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    url: JString,
    source_url: JString,
    request_type: JString,
) -> jni::sys::jstring {
    if handle == 0 {
        return std::ptr::null_mut();
    }
    let req_url = get_string(&mut env, &url);
    let src_url = get_string(&mut env, &source_url);
    let req_type = get_string(&mut env, &request_type);
    let request = match Request::new(&req_url, &src_url, &req_type) {
        Ok(r) => r,
        Err(_) => return std::ptr::null_mut(),
    };
    let wrapper = unsafe { &*(handle as *const NativeEngine) };
    let result_json = match wrapper.engine.lock() {
        Ok(engine) => {
            let res = engine.check_network_request(&request);
            let redirect = res.redirect.unwrap_or_default();
            let important = if res.important { "true" } else { "false" };
            let matched = if res.matched { "true" } else { "false" };
            format!(
                "{{\"matched\":{},\"important\":{},\"redirect\":\"{}\"}}",
                matched,
                important,
                redirect.replace('\\', "\\\\").replace('"', "\\\"")
            )
        }
        Err(_) => return std::ptr::null_mut(),
    };
    env.new_string(result_json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_streamtv_browser_browser_AdBlockNativeBridge_nativeIsLoaded(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    if handle != 0 {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_streamtv_browser_browser_AdBlockNativeBridge_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut NativeEngine));
        }
    }
}
