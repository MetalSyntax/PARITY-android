# Benchmark UX/UI y Funcionalidades: Monto, La Mandarina y Arco App → Parity

Análisis comparativo de **Monto** (`https://www.montoapp.net/`), **La Mandarina** (`https://lamandarina.io/` · WebAPK `org.chromium.webapk.a85b39430f8a5a469_v2`) y **Arco App** (`com.shaddai_s.arcoapp` v3.2.0) para extraer ideas de UX/UI y funcionalidades implementables en **PARITY** (`parity-kotlin`).

> **APKs de referencia guardadas en:** `/Users/metalsyntax/Downloads/Parity/referencias/`
> - `arco-app/` (`base.apk` + splits `arm64_v8a`, `es`, `en`, `xxhdpi`)
> - `la-mandarina/` (`base.apk` WebAPK de `lamandarina.io`)
> - **Monto**: PWA web en `https://www.montoapp.net/` (sin APK nativa instalada en el teléfono)

---

## 1. Desglose por Aplicación

### A. Monto (`montoapp.net`)
**Enfoque:** Calculadora-conversor ultra rápida orientada al uso inmediato en la calle ("abrir y calcular sin fricción").

**UX/UI:**
- **Calculadora como pantalla principal:** Teclado numérico grande, limpio y de alto contraste con operaciones básicas (`C`, `⌫`, `÷`, `×`, `−`, `+`, `.`, `=`) y resultado simultáneo en `$` y `Bs`.
- **Selector de tasa en cabecera (`939.55 Bs ▼`):** Desplegable directo arriba con **Dólar BCV**, **Euro BCV**, **USDT**, **Tasa fin de semana** y **Tasa personalizada** con botón **Fijar**.
- **Microinteracción de copia con descubrimiento:** Hint sutil (*"¿Lo sabías? Si dejas presionado aquí podrás copiar..."*) + botón dedicado de copiar conversión.
- **Calculadora Auxiliar (dual):** Segundo bloque de calculadora independiente y simultáneo debajo de la principal para llevar dos cuentas a la vez (monetizado como Premium en Monto).
- **Menú ligero:** `Historial`, `Tasas anteriores`, `Tema`, `Compartir App`, `Novedades (+1)` con bandeja de anuncios, botón directo de `Actualizar tasas` e instalación PWA.

---

### B. La Mandarina (`lamandarina.io`)
**Enfoque:** Suite práctica para el día a día comercial en Venezuela (compras, restaurantes, pagos divididos y comparación BCV vs P2P).

**UX/UI:**
- **Tarjetas de tasas + Brecha porcentual:** Muestra **BCV (USD)**, **Binance P2P**, **Promedio (BCV + Binance)** y **EUR Oficial**, más un indicador explícito de **Diferencia porcentual (ej. `+15.18%`)** entre BCV y P2P.
- **Conversor multi-tasa y multi-moneda:** Permite alternar par (`USD ↔ VES`, `USD ↔ EUR`) y fuente (`BCV`, `Binance P2P`, `Promedio`) en un solo bloque con teclado integrado y modo **Conversión múltiple**.
- **Herramienta "Cuenta Real" (Comercios / Restaurantes):**
  - Selector de método de pago (`Bolívares` / `Dólares`).
  - Cargos activables con porcentaje editable al tocar: **IVA (16%)**, **Servicio (10%)**, **Propina (10%)** y botón **Agregar cargo**.
  - Divisor entre **N personas** (*"¿Cuántas personas pagan?"*) y desglose línea por línea (`Subtotal`, `IVA`, `Servicio`, `Propina`, `Total`).
- **Herramienta "Pago Mixto":**
  - Muestra BCV y Binance P2P lado a lado.
  - Recibe **Monto total de la cuenta** y **Monto que pagaré a tasa BCV**, calculando el restante a la otra tasa/moneda.
- **Tablas de Referencia Rápida:**
  - Lista precalculada de montos comunes (`$5, $10, $20, $50, $100, $250, $500, $750, $1.000`) ↔ `Bs.`, con toque para cambiar dirección (`USD → Bs` / `Bs → USD`) y **toque en cualquier fila para copiar**.
- **Historial** y **Modo Oscuro** limpio con disclaimers informativos claros.

---

### C. Arco App (`com.shaddai_s.arcoapp` v3.2.0)
**Enfoque:** Monitor de tasas minimalista en tema oscuro (`#09090b` + acento oliva `#749E58`) con foco en velocidad, widget y notificaciones.

**UX/UI y capacidades detectadas (`app.config` + ficha técnica):**
- **Widget nativo de Android (`ArcoRateWidget`):** Widget redimensionable (`140×40dp` a `440×440dp`) para ver **Dólar BCV, Euro y P2P** directamente en el launcher del teléfono (actualización cada 30 min).
- **Tareas en segundo plano y notificaciones (`expo-background-task` + `expo-notifications`):** Alertas automáticas cuando cambia la tasa oficial o P2P.
- **Gestos rápidos sin botones extra:** Deslizar para ajustar valores y triple toque para abrir calculadora integrada.
- **Historial e indicadores de evolución:** Seguimiento temporal de las tasas (BCV, Euro, Promedio P2P).
- **Escáner MLKit (`barcode-scanning`):** Soporte de cámara para escaneo rápido de códigos/QR.
- **UI Edge-to-Edge oscura:** Diseño limpio sin fricción visual.

---

## 2. Qué ya tiene Parity vs. Qué podemos implementar

Parity (`parity-kotlin`) ya cuenta con **USD, EUR, VES y USDT**, tasa BCV desde `ve.dolarapi.com`, convertidor en `Home.kt`, calculadora inline en `TxEditor.kt` y dashboard personalizable por widgets.

A continuación se listan **todas** las funcionalidades extraídas que se pueden incorporar, marcando las **más recomendadas** para el perfil de Parity (gestión financiera bimonetaria):

| Funcionalidad | Origen | Complejidad | Prioridad / Recomendación |
|---|---|---|---|
| **1. Tasa Binance P2P / USDT real + Brecha % (BCV vs P2P)** | La Mandarina / Arco / Monto | Media | ⭐⭐⭐ **Muy recomendada** — Parity ya maneja `Currency.USDT`, pero hoy falta comparar en vivo `BCV` vs `P2P/USDT` con el % de brecha (clave para decidir con qué moneda pagar). |
| **2. "Pago Mixto" (BCV + P2P / USD + VES)** | La Mandarina | Baja | ⭐⭐⭐ **Muy recomendada** — Permite calcular cuánto pagar en Bs (BCV) y cuánto en USD/USDT, con opción de **registrar las 2 transacciones en Parity** con un toque. |
| **3. "Cuenta Real" (IVA, Servicio, Propina, IGTF 3%, dividir entre N)** | La Mandarina | Baja | ⭐⭐⭐ **Muy recomendada** — Ideal al salir a comer o comprar; si además permite **"Guardar como gasto"** directo en `TxEditor`, supera a La Mandarina. |
| **4. Widget de Android (Glance) con tasas BCV / EUR / P2P** | Arco App | Media | ⭐⭐⭐ **Muy recomendada** — Ver las tasas (y opcionalmente el balance o acceso rápido a "+ Gasto") sin abrir la app aumenta muchísimo el uso diario. |
| **5. Notificación de cambio de tasa BCV (WorkManager)** | Arco App | Baja | ⭐⭐⭐ **Muy recomendada** — Aviso discreto cuando el BCV publica nueva tasa del día o cuando la brecha supera un umbral configurable. |
| **6. Tap / Long-press para copiar resultado + Tasa fijada/personalizada rápida** | Monto / La Mandarina | Muy baja | ⭐⭐⭐ **Muy recomendada** — En `Converter` de `Home.kt`, copiar el resultado con un toque (con feedback háptico) y fijar una tasa personalizada temporal. |
| **7. Calculadora Dual (Principal + Auxiliar)** | Monto | Baja | ⭐⭐ **Interesante** — Útil en el conversor expandido para comparar dos montos o dos tasas (ej. precio en BCV vs precio en efectivo/USDT) al mismo tiempo. |
| **8. Tablas de Referencia Rápida (`$5..$1000 ↔ Bs`)** | La Mandarina | Muy baja | ⭐⭐ **Interesante** — Vista modal rápida desde el conversor para revisar equivalencias comunes en la calle sin teclear, con toque para copiar. |
| **9. Historial de tasas + Tasas anteriores (fin de semana / fecha)** | Monto / Arco | Media | ⭐⭐ **Interesante** — Guardar caché local de tasas diarias para ver variación semanal y poder consultar/usar la tasa de un día anterior al registrar gastos atrasados. |
| **10. Gestos rápidos en el conversor (swipe para invertir moneda / limpiar)** | Arco App | Baja | ⭐ **Opcional** — Mejora la ergonomía con una mano, siempre acompañada de botón visible para descubribilidad. |
| **11. Escáner de precios / códigos** | Arco App | Alta | ⭐ **Opcional** — Parity ya tiene lector de recibos/comprobantes; solo aportaría si se integra con la Lista de Compras para escanear productos. |

---

## 3. Top 5 Recomendaciones de Alto Impacto para Parity

1. **Integración BCV + P2P/USDT + Brecha % en la cabecera y `Converter`**: Mostrar al lado del ticker USD/EUR el valor P2P/USDT y el porcentaje de brecha (`+X.XX%`). Ayuda al usuario a decidir instantáneamente si le conviene pagar en bolívares a BCV o en divisas.
2. **Módulo "Herramientas de Calle" (Cuenta Real + Pago Mixto + Tabla Rápida)** accesible desde `QuickActions` o como modal del `Converter`:
   - **Pago Mixto** conectado a cuentas reales de Parity (ej. pagar parte por Banco Nacional en Bs y el resto por Binance/Efectivo).
   - **Cuenta Real** con **IGTF (3%)**, **IVA (16%)**, **Servicio/Propina** y división entre N personas, con botón **"Registrar mi parte como gasto"**.
3. **Widget de pantalla de inicio (Jetpack Glance)**: Tarjeta compacta con Tasa USD BCV, EUR BCV, USDT/P2P, fecha de actualización y botón rápido `+` para abrir `TxEditor`.
4. **Alertas de nueva tasa (WorkManager)**: Comprobar actualización de `dolarapi` y enviar notificación local cuando cambie la tasa BCV (con interruptor en Ajustes).
5. **UX de Cero Fricción en el Conversor**: Toque/presión larga para copiar el monto convertido al portapapeles (con snackbar + vibración) y selector rápido de **Tasa personalizada / Fijada** sin salir de la pantalla.
