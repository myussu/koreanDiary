//! Prueba del reconocedor de escritura coreana de Windows.
//!
//! Abre una página local (http://127.0.0.1) donde se escribe con la tableta. La página manda la
//! tinta en el mismo formato que guarda la app Android y este programa la reconoce con el motor
//! de Windows, línea por línea como hace ML Kit en el celular, o la página entera de una vez.
//! Todo ocurre en esta computadora: nada sale a internet.

mod reconocedor;
mod tinta;

use reconocedor::{ANCHO_DIP, Palabra, Reconocedor, elegir_coreano};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::io::Read;
use std::time::Instant;
use tiny_http::{Header, Method, Request, Response, Server};

const PAGINA: &str = include_str!("pagina.html");
const MAX_CUERPO: usize = 20 * 1024 * 1024;

/// Alto de línea relativo al ancho de la hoja. En el celular son 64 dp sobre una hoja de unos
/// 412 dp; las muestras exportadas traen su propio valor.
const ALTO_LINEA_POR_DEFECTO: f32 = 64.0 / 412.0;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Pedido {
    tinta: Value,
    alto_linea: Option<f32>,
    reconocedor: Option<String>,
    /// "lineas" (por defecto, como el celular) o "pagina".
    modo: Option<String>,
}

#[derive(Serialize)]
struct Linea {
    linea: i64,
    texto: String,
    palabras: Vec<Palabra>,
    ms: f64,
}

fn main() {
    let rec = Reconocedor::nuevo();
    if std::env::args().nth(1).as_deref() == Some("--diario") {
        // El editor llama por tuberías privadas. No abre servidor, navegador ni ventana de prueba.
        let result = if std::env::args().nth(2).as_deref() == Some("modelo") {
            rec.reconocedores().map(|names| json!({"coreano": elegir_coreano(&names)}))
        } else {
            let mut request = String::new();
            std::io::stdin().take(MAX_CUERPO as u64 + 1).read_to_string(&mut request)
                .map_err(|e| e.to_string()).and_then(|_| {
                    if request.len() > MAX_CUERPO { Err("La página supera el tamaño del reconocedor".into()) }
                    else { reconocer(&rec, &request) }
                })
        };
        println!("{}", result.unwrap_or_else(|e| json!({"error": e})));
        return;
    }
    let servidor = match Server::http("127.0.0.1:0") {
        Ok(s) => s,
        Err(e) => {
            eprintln!("No se pudo abrir el servidor local: {e}");
            esperar_enter();
            return;
        }
    };
    let puerto = match servidor.server_addr().to_ip() {
        Some(a) => a.port(),
        None => {
            eprintln!("El servidor no tiene dirección IP");
            return;
        }
    };
    let url = format!("http://127.0.0.1:{puerto}/");

    println!("Prueba del reconocedor de escritura coreana");
    println!("===========================================");
    match rec.reconocedores() {
        Ok(lista) => {
            println!("Reconocedores instalados en Windows:");
            for n in &lista {
                println!("  - {n}");
            }
            match elegir_coreano(&lista) {
                Some(k) => println!("Coreano: {k}"),
                None => println!(
                    "\nNo identifiqué el coreano por su nombre. Si está en la lista, elígelo en la página; \
                     si no, instálalo en Configuración → Hora e idioma → Idioma y región → Coreano → \
                     Opciones de idioma → Escritura a mano."
                ),
            }
        }
        Err(e) => println!("Error: {e}"),
    }
    println!("\nPágina de prueba: {url}");
    println!("(Si no se abrió sola, cópiala en el navegador. Cierra esta ventana para terminar.)\n");
    abrir_navegador(&url);

    for pedido in servidor.incoming_requests() {
        atender(&rec, pedido, puerto);
    }
}

fn es_peticion_local_valida(host: Option<&str>, origin: Option<&str>, puerto: u16) -> bool {
    let host_ok = match host {
        Some(h) => {
            let h = h.trim();
            h.eq_ignore_ascii_case(&format!("127.0.0.1:{puerto}"))
                || h.eq_ignore_ascii_case(&format!("localhost:{puerto}"))
        }
        None => false,
    };
    if !host_ok {
        return false;
    }
    match origin {
        None => true,
        Some(o) => {
            let o = o.trim();
            o.eq_ignore_ascii_case(&format!("http://127.0.0.1:{puerto}"))
                || o.eq_ignore_ascii_case(&format!("http://localhost:{puerto}"))
        }
    }
}

fn validar_alto_linea(alto: Option<f32>) -> Result<f32, String> {
    match alto {
        None => Ok(ALTO_LINEA_POR_DEFECTO),
        Some(a) if a.is_finite() && (0.01..=5.0).contains(&a) => Ok(a),
        Some(_) => Err("Alto de línea inválido".into()),
    }
}

fn atender(rec: &Reconocedor, mut req: Request, puerto: u16) {
    let host = req.headers().iter().find(|h| h.field.equiv("Host")).map(|h| h.value.as_str());
    let origin = req.headers().iter().find(|h| h.field.equiv("Origin")).map(|h| h.value.as_str());
    if !es_peticion_local_valida(host, origin, puerto) {
        let _ = req.respond(Response::from_string("Origen no permitido").with_status_code(403));
        return;
    }
    let ruta = req.url().split('?').next().unwrap_or("/").to_string();
    let respuesta = match (req.method(), ruta.as_str()) {
        (Method::Get, "/") => html(PAGINA),
        (Method::Get, "/api/estado") => {
            let cuerpo = match rec.reconocedores() {
                Ok(lista) => json!({
                    "coreano": elegir_coreano(&lista),
                    "reconocedores": lista,
                    "altoLinea": ALTO_LINEA_POR_DEFECTO,
                    "version": env!("CARGO_PKG_VERSION"),
                }),
                Err(e) => json!({ "error": e, "reconocedores": [], "altoLinea": ALTO_LINEA_POR_DEFECTO }),
            };
            json_resp(&cuerpo)
        }
        (Method::Post, "/api/reconocer") => {
            let mut cuerpo = String::new();
            let leido = req.as_reader().take(MAX_CUERPO as u64 + 1).read_to_string(&mut cuerpo);
            if cuerpo.len() > MAX_CUERPO {
                let _ = req.respond(
                    json_resp(&json!({ "ok": false, "error": "La página supera el tamaño máximo permitido" }))
                        .with_status_code(413),
                );
                return;
            }
            let resultado = match leido {
                Ok(_) => reconocer(rec, &cuerpo),
                Err(e) => Err(format!("No se pudo leer el pedido: {e}")),
            };
            json_resp(&match resultado {
                Ok(v) => v,
                Err(e) => {
                    eprintln!("  error: {e}");
                    json!({ "ok": false, "error": e })
                }
            })
        }
        _ => Response::from_string("No encontrado").with_status_code(404),
    };
    let _ = req.respond(respuesta);
}

fn reconocer(rec: &Reconocedor, cuerpo: &str) -> Result<Value, String> {
    let pedido: Pedido = serde_json::from_str(cuerpo).map_err(|e| format!("Pedido inválido: {e}"))?;
    let trazos = tinta::leer(&pedido.tinta)?;
    if trazos.is_empty() {
        return Err("La hoja está vacía".into());
    }
    let alto = validar_alto_linea(pedido.alto_linea)?;
    let nombre = match pedido.reconocedor.filter(|n| !n.is_empty()) {
        Some(n) => n,
        None => elegir_coreano(&rec.reconocedores()?).ok_or("No hay reconocedor coreano instalado")?,
    };
    let modo_pagina = pedido.modo.as_deref() == Some("pagina");

    let inicio = Instant::now();
    let grupos = tinta::por_lineas(&trazos, alto);
    if grupos.len() > tinta::MAX_LINEAS {
        return Err("La página supera el máximo de líneas admitidas".into());
    }
    let mut lineas = Vec::new();
    if modo_pagina {
        // Toda la hoja en una sola llamada, en orden de lectura (líneas y, dentro, espacial).
        let todos: Vec<_> = grupos.iter().flat_map(|(_, ts)| ts.iter().cloned()).collect();
        let t0 = Instant::now();
        let palabras = rec.reconocer(&nombre, &todos, ANCHO_DIP, 0.0)?;
        lineas.push(Linea { linea: -1, texto: unir(&palabras), palabras, ms: ms(t0) });
    } else {
        for (n, ts) in &grupos {
            let t0 = Instant::now();
            // Igual que en el celular: cada línea se manda con su borde superior en y = 0.
            let dy = *n as f32 * alto * ANCHO_DIP;
            let palabras = rec.reconocer(&nombre, ts, ANCHO_DIP, dy)?;
            let texto = unir(&palabras);
            if !texto.is_empty() {
                lineas.push(Linea { linea: *n as i64, texto, palabras, ms: ms(t0) });
            }
        }
    }
    let total = ms(inicio);
    eprintln!(
        "Reconocidas {} línea(s), {} trazo(s), modo {}, {:.0} ms",
        lineas.len(),
        trazos.len(),
        if modo_pagina { "página" } else { "líneas" },
        total
    );
    Ok(json!({
        "ok": true,
        "reconocedor": nombre,
        "modo": if modo_pagina { "pagina" } else { "lineas" },
        "trazos": trazos.len(),
        "lineas": lineas,
        "msTotal": total,
    }))
}

fn unir(palabras: &[Palabra]) -> String {
    palabras
        .iter()
        .filter_map(|p| p.candidatas.first())
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
}

fn ms(t: Instant) -> f64 {
    (t.elapsed().as_secs_f64() * 10_000.0).round() / 10.0
}

fn cabecera(tipo: &str) -> Header {
    Header::from_bytes(&b"Content-Type"[..], tipo.as_bytes()).expect("cabecera válida")
}

fn html(s: &str) -> Response<std::io::Cursor<Vec<u8>>> {
    Response::from_string(s).with_header(cabecera("text/html; charset=utf-8"))
}

fn json_resp(v: &Value) -> Response<std::io::Cursor<Vec<u8>>> {
    Response::from_string(v.to_string()).with_header(cabecera("application/json; charset=utf-8"))
}

fn abrir_navegador(url: &str) {
    #[cfg(windows)]
    let _ = std::process::Command::new("cmd").args(["/C", "start", "", url]).spawn();
    #[cfg(not(windows))]
    let _ = url;
}

fn esperar_enter() {
    println!("Pulsa Enter para salir.");
    let _ = std::io::stdin().read_line(&mut String::new());
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn valida_host_y_origin_locales() {
        assert!(es_peticion_local_valida(Some("127.0.0.1:4321"), None, 4321));
        assert!(es_peticion_local_valida(Some("localhost:4321"), Some("http://localhost:4321"), 4321));
        assert!(!es_peticion_local_valida(Some("evil.example:4321"), None, 4321));
        assert!(!es_peticion_local_valida(Some("127.0.0.1:4321"), Some("http://evil.example"), 4321));
        assert!(!es_peticion_local_valida(None, None, 4321));
    }

    #[test]
    fn valida_alto_de_linea_finito_y_en_rango() {
        assert!(validar_alto_linea(None).is_ok());
        assert!(validar_alto_linea(Some(0.15)).is_ok());
        assert!(validar_alto_linea(Some(f32::INFINITY)).is_err());
        assert!(validar_alto_linea(Some(f32::NAN)).is_err());
        assert!(validar_alto_linea(Some(1e-38)).is_err());
        assert!(validar_alto_linea(Some(-0.2)).is_err());
    }
}
