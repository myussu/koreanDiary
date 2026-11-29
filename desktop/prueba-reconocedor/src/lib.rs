//! El lienzo de AWT recibe las posiciones como ratón. Conserva la presión y la goma de los
//! mensajes de lápiz de su propia ventana; AWT sigue recibiendo y procesando todos los mensajes.
#![cfg(windows)]

use std::collections::{HashMap, VecDeque};
use std::sync::{LazyLock, Mutex};
use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
use windows::Win32::System::SystemInformation::GetTickCount64;
use windows::Win32::UI::Input::Pointer::{GetPointerPenInfo, POINTER_PEN_INFO};
use windows::Win32::UI::WindowsAndMessaging::*;

static ORIGINAL: LazyLock<Mutex<HashMap<usize, isize>>> = LazyLock::new(Mutex::default);
static SAMPLES: LazyLock<Mutex<VecDeque<(u32, i32)>>> = LazyLock::new(Mutex::default);

/// Se llama solo con el HWND del lienzo de Compose. La ventana conserva este procedimiento
/// hasta WM_NCDESTROY. El puntero original siempre se usa para continuar la cadena de mensajes.
#[unsafe(no_mangle)]
pub extern "system" fn diario_observar_lapiz(hwnd: HWND) -> i32 {
    let mut pid = 0;
    unsafe { GetWindowThreadProcessId(hwnd, Some(&mut pid)) };
    if pid != std::process::id() { return 0; }
    let mut previous = ORIGINAL.lock().unwrap_or_else(|e| e.into_inner());
    if previous.contains_key(&(hwnd.0 as usize)) { return 1; }
    let original = unsafe { SetWindowLongPtrW(hwnd, GWLP_WNDPROC, pen_window as *const () as isize) };
    if original == 0 { return 0; }
    previous.insert(hwnd.0 as usize, original);
    1
}

unsafe extern "system" fn pen_window(hwnd: HWND, msg: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    let original = {
        let mut map = ORIGINAL.lock().unwrap_or_else(|e| e.into_inner());
        if msg == WM_NCDESTROY { map.remove(&(hwnd.0 as usize)) } else { map.get(&(hwnd.0 as usize)).copied() }
    };
    if matches!(msg, WM_POINTERDOWN | WM_POINTERUPDATE | WM_POINTERUP) {
        let mut pen = POINTER_PEN_INFO::default();
        if unsafe { GetPointerPenInfo((w.0 & 0xffff) as u32, &mut pen) }.is_ok() {
            let pressure = if pen.penMask & PEN_MASK_PRESSURE != 0 { pen.pressure.min(1024) as i32 } else { 512 };
            let eraser = pen.penFlags & (PEN_FLAG_ERASER | PEN_FLAG_INVERTED) != 0;
            let mut samples = SAMPLES.lock().unwrap_or_else(|e| e.into_inner());
            if samples.len() == 128 { samples.pop_front(); }
            samples.push_back((pen.pointerInfo.dwTime, pressure | if eraser { 2048 } else { 0 }));
        }
    }
    match original {
        Some(address) => unsafe { CallWindowProcW(std::mem::transmute::<isize, WNDPROC>(address), hwnd, msg, w, l) },
        None => unsafe { DefWindowProcW(hwnd, msg, w, l) },
    }
}

/// Busca la muestra de la hora del MouseEvent, no la última: Swing puede ir varios puntos detrás.
#[unsafe(no_mangle)]
pub extern "system" fn diario_muestra_lapiz(age_ms: u32) -> i32 {
    let time = (unsafe { GetTickCount64() } as u32).wrapping_sub(age_ms);
    let samples = SAMPLES.lock().unwrap_or_else(|e| e.into_inner());
    samples.iter().rev().min_by_key(|(t, _)| time.wrapping_sub(*t).cast_signed().unsigned_abs())
        .filter(|(t, _)| time.wrapping_sub(*t).cast_signed().unsigned_abs() <= 48)
        .map_or(-1, |(_, value)| *value)
}
