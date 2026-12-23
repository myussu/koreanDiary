//! Modelo de tinta compartido con la app Android (`ink/Ink.kt`).
//!
//! Formato v2 de `InkSerializer`: `{"v": 2, "s": [[x, y, t, p, x, y, t, p, ...], ...]}`, con x e y
//! normalizadas al ancho de la hoja (x va de 0 a 1). También se acepta el v1 sin presión.
//! La agrupación por líneas y el orden espacial son una copia fiel de `lineIndex` e `InkOrdering`,
//! para que el reconocedor de Windows reciba exactamente lo mismo que ML Kit en el celular.

use serde_json::Value;

pub const PRESION_MEDIA: f32 = 0.5;
pub const MAX_TRAZOS: usize = 20_000;
pub const MAX_PUNTOS_TOTAL: usize = 500_000;
pub const MAX_LINEAS: usize = 400;
pub const MAX_INDICE_LINEA: usize = 2_000;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Punto {
    pub x: f32,
    pub y: f32,
    pub t: i64,
    pub p: f32,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Trazo {
    pub puntos: Vec<Punto>,
}

impl Trazo {
    fn centro_y(&self) -> f32 {
        let (min, max) = self
            .puntos
            .iter()
            .fold((f32::MAX, f32::MIN), |(a, b), p| (a.min(p.y), b.max(p.y)));
        (min + max) / 2.0
    }

    /// Igual que `InkStroke.lineIndex`: la línea es la del centro vertical del trazo.
    pub fn linea(&self, alto_linea: f32) -> usize {
        if !alto_linea.is_finite() || alto_linea < 1e-4 {
            return 0;
        }
        let ratio = self.centro_y() / alto_linea;
        if !ratio.is_finite() || ratio <= 0.0 {
            return 0;
        }
        (ratio.floor() as usize).min(MAX_INDICE_LINEA)
    }
}

/// Lee la tinta en formato v2 (o v1). Las coordenadas quedan normalizadas al ancho (0..1).
pub fn leer(json: &Value) -> Result<Vec<Trazo>, String> {
    leer_con_profundidad(json, true)
}

fn leer_con_profundidad(json: &Value, permitir_cadena: bool) -> Result<Vec<Trazo>, String> {
    let (lista, paso) = match json {
        Value::Object(o) => {
            let v = o.get("v").and_then(Value::as_i64).unwrap_or(2);
            let s = o.get("s").and_then(Value::as_array).ok_or("Falta el campo \"s\" con los trazos")?;
            (s, if v >= 2 { 4 } else { 3 })
        }
        Value::Array(a) => (a, 3),
        Value::String(s) if permitir_cadena => {
            let interno: Value = serde_json::from_str(s).map_err(|e| format!("JSON de tinta inválido: {e}"))?;
            return leer_con_profundidad(&interno, false);
        }
        _ => return Err("La tinta debe ser un objeto {\"v\":2,\"s\":[...]}".into()),
    };
    if lista.len() > MAX_TRAZOS {
        return Err("La página supera el máximo de trazos admitidos".into());
    }
    let mut trazos = Vec::with_capacity(lista.len());
    let mut puntos_totales = 0usize;
    for arr in lista {
        let Some(nums) = arr.as_array() else { continue };
        let cantidad = nums.len() / paso;
        puntos_totales = puntos_totales.saturating_add(cantidad);
        if puntos_totales > MAX_PUNTOS_TOTAL {
            return Err("La página supera el máximo de puntos admitidos".into());
        }
        let mut puntos = Vec::with_capacity(cantidad);
        for c in nums.chunks_exact(paso) {
            let f = |v: &Value| v.as_f64().unwrap_or(0.0);
            let x = f(&c[0]) as f32;
            let y = f(&c[1]) as f32;
            if !x.is_finite() || !y.is_finite() {
                return Err("La tinta contiene coordenadas inválidas".into());
            }
            let p_raw = if paso == 4 { f(&c[3]) as f32 } else { PRESION_MEDIA };
            let p = if p_raw.is_finite() { p_raw.clamp(0.0, 1.0) } else { PRESION_MEDIA };
            puntos.push(Punto {
                x,
                y,
                t: c[2].as_i64().unwrap_or_else(|| f(&c[2]) as i64),
                p,
            });
        }
        if !puntos.is_empty() {
            trazos.push(Trazo { puntos });
        }
    }
    Ok(trazos)
}

/// Agrupa por línea (en orden) y ordena cada línea como `InkOrdering.spatialOrder`.
pub fn por_lineas(trazos: &[Trazo], alto_linea: f32) -> Vec<(usize, Vec<Trazo>)> {
    let mut lineas: std::collections::BTreeMap<usize, Vec<Trazo>> = Default::default();
    for t in trazos.iter().filter(|t| !t.puntos.is_empty()) {
        lineas.entry(t.linea(alto_linea)).or_default().push(t.clone());
    }
    lineas.into_iter().map(|(n, ts)| (n, orden_espacial(&ts, alto_linea))).collect()
}

/// Volver atrás más que esto (en altos de renglón) no pasa dentro de una sílaba: es una reescritura.
const ATRAS_LEJOS: f32 = 0.8;
/// Borrar y volver a escribir toma más que esto (ms); entre dos trazos seguidos casi nunca pasa tanto.
const PAUSA_MS: i64 = 700;
/// Hasta qué distancia una vocal a la derecha y arriba es de la misma sílaba que el 받침, al escribirlo.
const ALCANCE_AL_ESCRIBIR: f32 = 0.35;
/// Lo mismo al devolver un tramo a su lugar, más corto: a la derecha ya puede estar la sílaba siguiente.
const ALCANCE_AL_UBICAR: f32 = 0.2;
/// Un tramo más ancho que esto no es una vocal suelta (ㅏ, ㅓ, ㅣ), sino una sílaba.
const ANCHO_VOCAL: f32 = 0.18;

/// Copia de `InkOrdering.spatialOrder` (sin reescribir tiempos: Windows no los recibe). Se cambian juntas.
///
/// Lo escrito de corrido se deja como está, aunque la pluma vuelva atrás: en 꾸, 났 o 많 el 받침 o la
/// vocal empiezan más a la izquierda que la primera consonante, y ordenar esos trazos por su posición
/// desarmaba la sílaba. Solo se mueve lo reescrito: una sílaba borrada y vuelta a escribir a mitad de
/// línea queda al final, y ese tramo vuelve entero a su lugar.
pub fn orden_espacial(trazos: &[Trazo], alto_linea: f32) -> Vec<Trazo> {
    let mut ordenados: Vec<&Trazo> = Vec::with_capacity(trazos.len());
    let mut tramo: Vec<&Trazo> = Vec::new();
    for t in trazos.iter().filter(|t| !t.puntos.is_empty()) {
        if !tramo.is_empty() && empieza_tramo(t, &tramo, &ordenados, alto_linea) {
            ubicar(&mut tramo, &mut ordenados, alto_linea);
        }
        tramo.push(t);
    }
    ubicar(&mut tramo, &mut ordenados, alto_linea);
    ordenados.into_iter().cloned().collect()
}

/// ¿`t` ya no sigue lo que se venía escribiendo en `tramo`? `previos`: lo escrito antes de ese tramo.
fn empieza_tramo(t: &Trazo, tramo: &[&Trazo], previos: &[&Trazo], alto: f32) -> bool {
    let caja = Caja::de(&[t]);
    let derecha = Caja::de(tramo).max_x;
    // Hacia adelante solo se corta al pasar por encima de algo que ya estaba.
    if caja.min_x > derecha {
        return previos.iter().map(|p| Caja::de(&[p])).any(|p| p.centro_x() > derecha && p.centro_x() < caja.min_x);
    }
    if derecha - caja.max_x > alto * ATRAS_LEJOS {
        return true;
    }
    let anterior = tramo[tramo.len() - 1];
    let pausa = t.puntos[0].t.saturating_sub(anterior.puntos[anterior.puntos.len() - 1].t);
    if (0..=PAUSA_MS).contains(&pausa) {
        return false;
    }
    // Tras una pausa, lo delata un trazo de más a la derecha que se lee después; pegado no cuenta: es la misma letra.
    tramo.iter().map(|o| Caja::de(&[o])).any(|o| {
        let separado = o.min_x - caja.max_x > alto * 0.1 || o.min_y > caja.max_y;
        separado && o.centro_x() >= caja.centro_x() && lectura(&caja, &o, alto, ALCANCE_AL_ESCRIBIR) < 0
    })
}

/// Pone `tramo` entero donde menos trazos quedan del lado equivocado; si da igual, al final. Lo deja vacío.
fn ubicar<'a>(tramo: &mut Vec<&'a Trazo>, ordenados: &mut Vec<&'a Trazo>, alto: f32) {
    if tramo.is_empty() {
        return;
    }
    let caja = Caja::de(tramo);
    let lados: Vec<i32> = ordenados.iter().map(|o| lectura(&caja, &Caja::de(&[o]), alto, ALCANCE_AL_UBICAR)).collect();
    let mut mal = lados.iter().filter(|l| **l > 0).count() as i32; // con el tramo delante de todo
    let mut mejor = mal;
    let mut lugar = 0;
    for (i, lado) in lados.iter().enumerate() {
        mal -= lado;
        if mal <= mejor {
            mejor = mal;
            lugar = i + 1;
        }
    }
    ordenados.splice(lugar..lugar, tramo.drain(..));
}

/// Qué se lee primero: -1 el tramo `caja`, 1 el trazo `o`, 0 si da igual (uno encima del otro).
fn lectura(caja: &Caja, o: &Caja, alto: f32, alcance: f32) -> i32 {
    let roce = alto * 0.05;
    let vertical = if caja.centro_y() < o.centro_y() && caja.max_y <= o.min_y + roce {
        -1
    } else if caja.centro_y() > o.centro_y() && caja.min_y >= o.max_y - roce {
        1
    } else {
        0
    };
    let encima = caja.max_x.min(o.max_x) - caja.min_x.max(o.min_x);
    let angosto = (caja.max_x - caja.min_x).min(o.max_x - o.min_x);
    if encima >= 0.0 && encima >= angosto / 2.0 {
        return vertical;
    }
    let a_la_izquierda = caja.centro_x() < o.centro_x();
    // La vocal va a la derecha y arriba del 받침, pero se escribe antes.
    let misma_silaba = -encima <= alto * alcance;
    if a_la_izquierda && vertical > 0 && misma_silaba {
        return 1;
    }
    if !a_la_izquierda && vertical < 0 && misma_silaba && caja.max_x - caja.min_x <= alto * ANCHO_VOCAL {
        return -1;
    }
    if a_la_izquierda { -1 } else { 1 }
}

struct Caja {
    min_x: f32,
    max_x: f32,
    min_y: f32,
    max_y: f32,
}

impl Caja {
    fn de(trazos: &[&Trazo]) -> Caja {
        let mut c = Caja { min_x: f32::MAX, max_x: f32::MIN, min_y: f32::MAX, max_y: f32::MIN };
        for p in trazos.iter().flat_map(|t| &t.puntos) {
            c.min_x = c.min_x.min(p.x);
            c.max_x = c.max_x.max(p.x);
            c.min_y = c.min_y.min(p.y);
            c.max_y = c.max_y.max(p.y);
        }
        c
    }

    fn centro_x(&self) -> f32 {
        (self.min_x + self.max_x) / 2.0
    }

    fn centro_y(&self) -> f32 {
        (self.min_y + self.max_y) / 2.0
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn trazo(x0: f32, x1: f32, y: f32) -> Trazo {
        Trazo {
            puntos: vec![
                Punto { x: x0, y, t: 0, p: 0.5 },
                Punto { x: x1, y, t: 10, p: 0.5 },
            ],
        }
    }

    #[test]
    fn lee_v2_con_presion() {
        let t = leer(&json!({"v": 2, "s": [[0.1, 0.2, 5, 0.8, 0.3, 0.2, 9, 0.6]]})).unwrap();
        assert_eq!(t.len(), 1);
        assert_eq!(t[0].puntos[1], Punto { x: 0.3, y: 0.2, t: 9, p: 0.6 });
    }

    #[test]
    fn lee_v1_sin_presion_y_texto() {
        let t = leer(&json!("[[0.1, 0.2, 5, 0.3, 0.2, 9]]")).unwrap();
        assert_eq!(t[0].puntos.len(), 2);
        assert_eq!(t[0].puntos[0].p, PRESION_MEDIA);
    }

    #[test]
    fn rechaza_formato_raro() {
        assert!(leer(&json!(42)).is_err());
        assert!(leer(&json!({"v": 2})).is_err());
    }

    #[test]
    fn agrupa_por_centro_vertical() {
        let alto = 0.15;
        let ts = vec![trazo(0.1, 0.2, 0.05), trazo(0.1, 0.2, 0.32), trazo(0.3, 0.4, 0.07)];
        let lineas = por_lineas(&ts, alto);
        assert_eq!(lineas.iter().map(|l| l.0).collect::<Vec<_>>(), vec![0, 2]);
        assert_eq!(lineas[0].1.len(), 2);
    }

    #[test]
    fn silaba_reescrita_vuelve_a_su_lugar() {
        // Escrito: A (0.0–0.1), C (0.4–0.5) y al final se reescribe B (0.2–0.3) en medio.
        let a = trazo(0.0, 0.1, 0.05);
        let c = trazo(0.4, 0.5, 0.05);
        let b = trazo(0.2, 0.3, 0.05);
        let orden = orden_espacial(&[a.clone(), c.clone(), b.clone()], 0.15);
        assert_eq!(orden, vec![a, b, c]);
    }

    #[test]
    fn dentro_de_una_silaba_respeta_el_orden_de_escritura() {
        // Trazos que se solapan (misma sílaba): se mantiene el orden en que se escribieron.
        let t1 = trazo(0.10, 0.20, 0.05);
        let t2 = trazo(0.12, 0.18, 0.06);
        let t3 = trazo(0.11, 0.19, 0.07);
        let orden = orden_espacial(&[t1.clone(), t2.clone(), t3.clone()], 0.15);
        assert_eq!(orden, vec![t1, t2, t3]);
    }

    /// «꾸많았» trazo por trazo (x0, y0, x1, y1), con las mismas formas que `InkOrderingTest` (alto 100).
    fn silabas() -> Vec<Vec<[f32; 4]>> {
        vec![
            vec![[4., 10., 24., 40.], [30., 10., 54., 44.], [0., 48., 52., 54.], [30., 56., 32., 80.]],
            vec![
                [73., 10., 75., 40.], [72., 10., 96., 40.], [73., 40., 94., 42.], [110., 8., 114., 42.], [114., 24., 124., 26.],
                [66., 58., 88., 80.], [96., 56., 110., 58.], [92., 62., 114., 64.], [98., 66., 114., 84.],
            ],
            vec![
                [146., 10., 164., 32.], [178., 8., 181., 32.], [184., 26., 194., 28.],
                [138., 56., 148., 74.], [144., 62., 160., 70.], [161., 54., 176., 74.], [170., 60., 184., 70.],
            ],
        ]
    }

    /// Escribe las sílabas en ese orden, con `entre` ms entre trazos y `pausa` ms antes de cada sílaba.
    fn escribir(silabas: &[Vec<[f32; 4]>], entre: i64, pausa: i64) -> Vec<Trazo> {
        let mut t = 0;
        let mut trazos = Vec::new();
        for silaba in silabas {
            t += pausa - entre;
            for [x0, y0, x1, y1] in silaba {
                t += entre;
                trazos.push(Trazo { puntos: vec![Punto { x: *x0, y: *y0, t, p: 0.5 }, Punto { x: *x1, y: *y1, t: t + 100, p: 0.5 }] });
                t += 100;
            }
        }
        trazos
    }

    fn formas(trazos: &[Trazo]) -> Vec<[f32; 4]> {
        trazos.iter().map(|t| [t.puntos[0].x, t.puntos[0].y, t.puntos[1].x, t.puntos[1].y]).collect()
    }

    #[test]
    fn lo_escrito_de_corrido_no_se_desarma() {
        let s = silabas();
        let escrito = s.concat();
        assert_eq!(formas(&orden_espacial(&escribir(&s, 150, 150), 100.)), escrito);
        // Pensar antes de cada trazo tampoco lo cambia.
        assert_eq!(formas(&orden_espacial(&escribir(&s, 5_000, 5_000), 100.)), escrito);
    }

    #[test]
    fn cualquier_silaba_reescrita_vuelve_a_su_lugar() {
        let s = silabas();
        for k in 0..s.len() {
            let mut orden = s.clone();
            let reescrita = orden.remove(k);
            orden.push(reescrita);
            assert_eq!(formas(&orden_espacial(&escribir(&orden, 150, 1_500), 100.)), s.concat(), "sílaba {k}");
        }
    }

    #[test]
    fn rechaza_cadenas_anidadas_y_acota_linea_extrema() {
        assert!(leer(&json!("\"[[0.1,0.2,0]]\"")).is_err());
        let t = trazo(0.1, 0.2, 10.0);
        assert_eq!(t.linea(f32::INFINITY), 0);
        assert_eq!(t.linea(f32::NAN), 0);
        assert_eq!(t.linea(1e-38), 0);
        assert_eq!(t.linea(0.001), MAX_INDICE_LINEA);
    }
}
