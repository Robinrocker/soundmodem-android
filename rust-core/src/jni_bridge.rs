use crate::modem::{self, Demodulator};
use jni::{
    objects::{JFloatArray, JObject, JString},
    sys::{jfloat, jfloatArray, jint, jstring},
    JNIEnv,
};
use std::{
    panic::{catch_unwind, AssertUnwindSafe},
    sync::Mutex,
};

static RX: Mutex<Option<Demodulator>> = Mutex::new(None);
fn input(env: &mut JNIEnv, text: &JString) -> jni::errors::Result<String> {
    if text.is_null() {
        return Ok(String::new());
    }
    Ok(env.get_string(text)?.into())
}
fn json<T: serde::Serialize + Default>(
    mut env: JNIEnv,
    run: impl FnOnce(&mut JNIEnv) -> jni::errors::Result<T>,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let value = run(&mut env)?;
        let s = serde_json::to_string(&value).unwrap_or_default();
        env.new_string(s).map(|s| s.into_raw())
    }));
    if let Ok(Ok(s)) = result {
        return s;
    }
    let _ = env.exception_clear();
    let fallback = serde_json::to_string(&T::default()).unwrap_or_else(|_| "{}".into());
    env.new_string(fallback)
        .map(|s| s.into_raw())
        .unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_local_soundmodem_nativebridge_SoundModemNative_modulateText(
    mut env: JNIEnv,
    _obj: JObject,
    text: JString,
    mode: jint,
    rate: jint,
) -> jfloatArray {
    let result = catch_unwind(AssertUnwindSafe(|| -> jni::errors::Result<_> {
        let pcm = modem::modulate_text(&input(&mut env, &text)?, mode, rate);
        let arr = env.new_float_array(pcm.len() as jint)?;
        if !pcm.is_empty() {
            env.set_float_array_region(&arr, 0, &pcm)?;
        }
        Ok(arr.into_raw())
    }));
    if let Ok(Ok(a)) = result {
        return a;
    }
    let _ = env.exception_clear();
    env.new_float_array(0)
        .map(|a| a.into_raw())
        .unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_local_soundmodem_nativebridge_SoundModemNative_pushAudioFrame(
    env: JNIEnv,
    _obj: JObject,
    samples: JFloatArray,
    rate: jint,
    mode: jint,
) -> jstring {
    json(env, |env| {
        let n = if samples.is_null() {
            0
        } else {
            env.get_array_length(&samples)? as usize
        };
        let mut guard = RX.lock().unwrap_or_else(|e| e.into_inner());
        let rx = guard.get_or_insert_with(Default::default);
        let mut buf = [0f32; 4096];
        let mut status = rx.push(&[], rate, mode);
        for i in (0..n).step_by(buf.len()) {
            let count = (n - i).min(buf.len());
            env.get_float_array_region(&samples, i as jint, &mut buf[..count])?;
            let next = rx.push(&buf[..count], rate, mode);
            if next.state == modem::State::Decoded || status.state != modem::State::Decoded {
                status = next;
            }
        }
        Ok(status)
    })
}

#[no_mangle]
pub extern "system" fn Java_local_soundmodem_nativebridge_SoundModemNative_resetDemodulator(
    _env: JNIEnv,
    _obj: JObject,
) {
    let _ = catch_unwind(|| {
        *RX.lock().unwrap_or_else(|e| e.into_inner()) = None;
    });
}

#[no_mangle]
pub extern "system" fn Java_local_soundmodem_nativebridge_SoundModemNative_inspectFrame(
    env: JNIEnv,
    _obj: JObject,
    text: JString,
    mode: jint,
) -> jstring {
    json(env, |env| {
        Ok(modem::inspect_frame(&input(env, &text)?, mode))
    })
}

#[no_mangle]
pub extern "system" fn Java_local_soundmodem_nativebridge_SoundModemNative_loopbackTest(
    env: JNIEnv,
    _obj: JObject,
    text: JString,
    mode: jint,
    rate: jint,
    noise: jfloat,
) -> jstring {
    json(env, |env| {
        Ok(modem::loopback_test(&input(env, &text)?, mode, rate, noise))
    })
}
