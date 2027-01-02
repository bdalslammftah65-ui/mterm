mod pty;
mod term;
use jni::{JNIEnv, objects::{JByteArray, JIntArray, JObject, JString}, sys::{jboolean, jint, jlong}};
use pty::{lock, Session};
use std::sync::atomic::Ordering::SeqCst;
use term::{FLAG_BOLD, FLAG_INV, FLAG_UNDERLINE};

unsafe fn get<'a>(h: jlong) -> &'a Session { &*(h as *const Session) }

#[no_mangle]
pub extern "system" fn Java_dev_mt_term_NativeBridge_create(mut env: JNIEnv, _: JObject,
    shell: JString, home: JString, rows: jint, cols: jint) -> jlong {
    let Ok(shell) = env.get_string(&shell).map(String::from) else { return 0 };
    let Ok(home) = env.get_string(&home).map(String::from) else { return 0 };
    match Session::spawn(&shell, &home, rows as u16, cols as u16) {
        Ok(s) => Box::into_raw(Box::new(s)) as jlong,
        Err(_) => 0,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_mt_term_NativeBridge_destroy(_: JNIEnv, _: JObject, h: jlong) {
    drop(Box::from_raw(h as *mut Session));
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_mt_term_NativeBridge_write(env: JNIEnv, _: JObject, h: jlong, d: JByteArray) {
    if let Ok(v) = env.convert_byte_array(&d) { get(h).write(&v) }
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_mt_term_NativeBridge_resize(_: JNIEnv, _: JObject, h: jlong, r: jint, c: jint) {
    get(h).resize(r as u16, c as u16)
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_mt_term_NativeBridge_generation(_: JNIEnv, _: JObject, h: jlong) -> jint {
    get(h).shared.generation.load(SeqCst) as jint
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_mt_term_NativeBridge_exitCode(_: JNIEnv, _: JObject, h: jlong) -> jint {
    get(h).shared.exit.load(SeqCst)
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_mt_term_NativeBridge_appCursor(_: JNIEnv, _: JObject, h: jlong) -> jboolean {
    lock(&get(h).shared.term).app_cursor as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_mt_term_NativeBridge_snapshot(env: JNIEnv, _: JObject,
    h: jlong, scroll: jint, out: JIntArray) -> jint {
    let shared = &get(h).shared;
    let mut v = lock(&shared.frame);
    v.clear();
    {
        let t = lock(&shared.term);
        let back = (scroll.max(0) as usize).min(t.history.len());
        let cur = if t.y + back < t.rows { (t.y + back) as i32 } else { -1 };
        v.extend([t.rows as i32, t.cols as i32, cur, t.x.min(t.cols - 1) as i32, t.history.len() as i32]);
        for line in t.history.iter().skip(t.history.len() - back).chain(t.screen.iter()).take(t.rows) {
            for i in 0..t.cols {
                let (ch, mut fg, mut bg, flags) = line.get(i).map_or((' ', 0, 0, 0), |c| (c.c, c.fg, c.bg, c.flags));
                if flags & FLAG_INV != 0 {
                    let f = if fg == 0 { 0xffe8e8e8 } else { fg };
                    fg = if bg == 0 { 0xff101010 } else { bg };
                    bg = f;
                }
                let mut packed = ch as u32;
                if flags & FLAG_BOLD != 0 { packed |= 1 << 24; }
                if flags & FLAG_UNDERLINE != 0 { packed |= 1 << 25; }
                v.extend([packed as i32, fg as i32, bg as i32]);
            }
        }
    }
    let need = v.len() as jint;
    match env.get_array_length(&out) {
        Ok(len) if len >= need => if env.set_int_array_region(&out, 0, &v).is_ok() { need } else { 0 },
        Ok(_) => -need,
        Err(_) => 0,
    }
}
