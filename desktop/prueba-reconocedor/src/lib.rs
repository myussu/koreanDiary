//! El lienzo de AWT recibe las posiciones como ratón. Conserva la presión y la goma de los
//! mensajes de lápiz de su propia ventana; AWT sigue recibiendo y procesando todos los mensajes.
#![cfg(windows)]

use std::collections::{HashMap, VecDeque};
use std::sync::{LazyLock, Mutex};
use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
use windows::Win32::System::SystemInformation::GetTickCount64;
use windows::Win32::UI::Input::Pointer::{GetPointerPenInfo, POINTER_PEN_INFO};
use windows::Win32::UI::WindowsAndMessaging::*;

const MAX_SAMPLES: usize = 128;
const MAX_DELTA_MS: u32 = 48;

/// Serializa llamadas concurrentes a `diario_observar_lapiz`; `pen_window` nunca toma este lock.
static ATTACH_LOCK: LazyLock<Mutex<()>> = LazyLock::new(Mutex::default);
static ORIGINAL: LazyLock<Mutex<HashMap<usize, isize>>> = LazyLock::new(Mutex::default);
static SAMPLES: LazyLock<Mutex<VecDeque<(u32, i32)>>> = LazyLock::new(Mutex::default);

/// Se llama solo con el HWND del lienzo de Compose. La ventana conserva este procedimiento
/// hasta WM_NCDESTROY. El puntero original siempre se usa para continuar la cadena de mensajes.
#[unsafe(no_mangle)]
pub extern "system" fn diario_observar_lapiz(hwnd: HWND) -> i32 {
    let mut pid = 0;
    unsafe { GetWindowThreadProcessId(hwnd, Some(&mut pid)) };
    if pid != std::process::id() {
        return 0;
    }
    let _attach_guard = ATTACH_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let key = hwnd.0 as usize;
    let ours = pen_window as *const () as isize;
    let current = unsafe { GetWindowLongPtrW(hwnd, GWLP_WNDPROC) };
    if current == 0 {
        return 0;
    }
    if current == ours {
        return 1;
    }
    {
        let mut previous = ORIGINAL.lock().unwrap_or_else(|e| e.into_inner());
        if previous.contains_key(&key) {
            return 1;
        }
        // Registrar el WNDPROC actual antes de llamar a Win32 y soltar el mutex: así `pen_window`
        // nunca cae en deadlock reentrante ni pierde el puntero original si AWT despacha un mensaje al instante.
        previous.insert(key, current);
    }
    let actual = unsafe { SetWindowLongPtrW(hwnd, GWLP_WNDPROC, ours) };
    if actual == 0 {
        let mut previous = ORIGINAL.lock().unwrap_or_else(|e| e.into_inner());
        previous.remove(&key);
        return 0;
    }
    if actual != current && actual != ours {
        let mut previous = ORIGINAL.lock().unwrap_or_else(|e| e.into_inner());
        previous.insert(key, actual);
    }
    1
}

unsafe extern "system" fn pen_window(hwnd: HWND, msg: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    let original = {
        let mut map = ORIGINAL.lock().unwrap_or_else(|e| e.into_inner());
        if msg == WM_NCDESTROY {
            map.remove(&(hwnd.0 as usize))
        } else {
            map.get(&(hwnd.0 as usize)).copied()
        }
    };
    if matches!(msg, WM_POINTERDOWN | WM_POINTERUPDATE | WM_POINTERUP) {
        let mut pen = POINTER_PEN_INFO::default();
        if unsafe { GetPointerPenInfo((w.0 & 0xffff) as u32, &mut pen) }.is_ok() {
            let timestamp = effective_timestamp(pen.pointerInfo.dwTime, || unsafe { GetTickCount64() as u32 });
            let encoded = encode_pen_sample(pen.penMask, pen.pressure, pen.penFlags);
            let mut samples = SAMPLES.lock().unwrap_or_else(|e| e.into_inner());
            record_sample(&mut samples, timestamp, encoded);
        }
    }
    let ours = pen_window as *const () as isize;
    match original {
        Some(address) if address != 0 && address != ours => unsafe {
            CallWindowProcW(std::mem::transmute::<isize, WNDPROC>(address), hwnd, msg, w, l)
        },
        _ => unsafe { DefWindowProcW(hwnd, msg, w, l) },
    }
}

/// Busca la muestra de la hora del MouseEvent, no la última: Swing puede ir varios puntos detrás.
#[unsafe(no_mangle)]
pub extern "system" fn diario_muestra_lapiz(age_ms: u32) -> i32 {
    let now = unsafe { GetTickCount64() as u32 };
    let samples = SAMPLES.lock().unwrap_or_else(|e| e.into_inner());
    find_sample(&samples, now, age_ms)
}

/// Algunos controladores de lápiz dejan `POINTER_INFO.dwTime` en 0: en ese caso se usa el reloj del sistema.
fn effective_timestamp<F: FnOnce() -> u32>(dw_time: u32, now_ms: F) -> u32 {
    if dw_time != 0 { dw_time } else { now_ms() }
}

fn encode_pen_sample(pen_mask: u32, pressure: u32, pen_flags: u32) -> i32 {
    let p = if pen_mask & PEN_MASK_PRESSURE != 0 {
        pressure.min(1024) as i32
    } else {
        512
    };
    let eraser = pen_flags & (PEN_FLAG_ERASER | PEN_FLAG_INVERTED) != 0;
    p | if eraser { 2048 } else { 0 }
}

fn record_sample(samples: &mut VecDeque<(u32, i32)>, timestamp: u32, value: i32) {
    if samples.len() >= MAX_SAMPLES {
        samples.pop_front();
    }
    samples.push_back((timestamp, value));
}

fn find_sample(samples: &VecDeque<(u32, i32)>, now_ms: u32, age_ms: u32) -> i32 {
    let target = now_ms.wrapping_sub(age_ms);
    samples
        .iter()
        .rev()
        .min_by_key(|(t, _)| target.wrapping_sub(*t).cast_signed().unsigned_abs())
        .filter(|(t, _)| target.wrapping_sub(*t).cast_signed().unsigned_abs() <= MAX_DELTA_MS)
        .map_or(-1, |(_, value)| *value)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dw_time_cero_usa_reloj_actual() {
        assert_eq!(effective_timestamp(0, || 12_345), 12_345);
        assert_eq!(effective_timestamp(9_000, || 12_345), 9_000);
    }

    #[test]
    fn codifica_presion_tope_y_goma() {
        assert_eq!(encode_pen_sample(PEN_MASK_PRESSURE, 700, 0), 700);
        assert_eq!(encode_pen_sample(PEN_MASK_PRESSURE, 5_000, 0), 1024);
        assert_eq!(encode_pen_sample(0, 100, 0), 512);
        assert_eq!(encode_pen_sample(PEN_MASK_PRESSURE, 300, PEN_FLAG_ERASER), 300 | 2048);
        assert_eq!(encode_pen_sample(PEN_MASK_PRESSURE, 300, PEN_FLAG_INVERTED), 300 | 2048);
    }

    #[test]
    fn busca_muestra_cercana_incluso_en_desbordamiento_u32() {
        let mut samples = VecDeque::new();
        record_sample(&mut samples, u32::MAX - 5, 600);
        record_sample(&mut samples, 10, 800);
        // `now = 15`, `age = 20` -> target = u32::MAX - 4 (a 1 ms de la primera muestra).
        assert_eq!(find_sample(&samples, 15, 20), 600);
        assert_eq!(find_sample(&samples, 15, 4), 800);
        // Demasiado vieja (> 48 ms): devuelve -1.
        assert_eq!(find_sample(&samples, 100, 0), -1);
    }

    #[test]
    fn buffer_mantiene_tope_de_128_muestras() {
        let mut samples = VecDeque::new();
        for i in 0..200u32 {
            record_sample(&mut samples, i + 1, i as i32);
        }
        assert_eq!(samples.len(), MAX_SAMPLES);
        assert_eq!(samples.front().copied(), Some((73, 72)));
        assert_eq!(samples.back().copied(), Some((200, 199)));
    }
}
