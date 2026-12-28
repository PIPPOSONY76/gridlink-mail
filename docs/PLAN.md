# Plan del proyecto Gridlink Mail + Google

## Objetivo del proyecto

Mantener la interfaz actual de Gridlink Mail e incorporar, de forma gradual, inicio
de sesión con Google e integraciones con Gmail, Google Calendar, Google Tasks y
Google Contacts. La interfaz y la documentación del proyecto estarán en español.
En una etapa posterior, se podrán agregar resúmenes con Gemini de correos y de
notificaciones de WhatsApp, para consultar lo importante sin abrir WhatsApp.

El repositorio ya contiene el módulo Android `:app` y los módulos `:core:jmap`,
`:core:imap`, `:core:dav`, `:core:data` y `:libs:openpgp-api`. Las etapas deben
respetar esta estructura y reutilizar la interfaz y las capacidades existentes
cuando corresponda; este plan no presupone que los servicios de Google ya estén
integrados.

## Estado actual

**Etapa 0: planificación, completada y fusionada en `proyecto/google-v2`.**
La Etapa 1 — base de Google OAuth — está en revisión y no habilita el inicio de
la Etapa 2 sin aprobación explícita del usuario.

## Etapas

Cada etapa se trabaja y se entrega en un pull request en borrador hacia
`proyecto/google-v2`. La etapa solo se considera aceptada después de que GitHub
Actions termine correctamente y el usuario revise y apruebe los cambios. No se
avanza a la etapa siguiente ni se hace merge sin aprobación del usuario.

### Etapa 0 — Planificación

- **Incluye:** documentar el objetivo, las etapas, las verificaciones y el estado
  actual del proyecto.
- **No incluye:** cambios en la aplicación, configuración de Google ni funciones
  nuevas.
- **Verificación:** revisar que el plan y las instrucciones estén en español, que
  identifiquen los módulos reales y que el PR borrador tenga como base
  `proyecto/google-v2`; revisión y aceptación del usuario.

### Etapa 1 — Base de Google OAuth

- **Incluye:** definir y establecer el flujo de autorización de Google para
  Android, el inicio y cierre de sesión, el manejo seguro de credenciales y los
  estados de error y revocación necesarios para habilitar las integraciones.
  Mantener este trabajo acotado al módulo `:app` y a los componentes comunes que
  requiera la arquitectura existente.
- **No incluye:** acceso a Gmail, Calendar, Tasks o Contacts; resúmenes con Gemini
  ni notificaciones de WhatsApp.
- **Verificación:** GitHub Actions debe ejecutar los tests unitarios existentes
  (`:core:jmap:test`, `:core:imap:test`, `:core:dav:test`,
  `:core:data:testDebugUnitTest` y `:app:testDebugUnitTest`) y
  `:app:assembleDebug`; revisión del flujo y de los permisos solicitados por el
  usuario antes de aceptar.

### Etapa 2 — Integración inicial con Gmail

- **Incluye:** conectar la cuenta autorizada, presentar y leer correo de Gmail
  dentro de la interfaz actual, y cubrir los flujos básicos de organización del
  correo acordados para esta integración. La nueva experiencia debe estar en
  español.
- **No incluye:** Calendar, Tasks, Contacts, funciones de Gemini ni reemplazar o
  rediseñar la interfaz actual.
- **Verificación:** los tests relevantes del módulo `:app` y de los módulos
  `:core:*` afectados, además del ensamblado `:app:assembleDebug`, deben pasar en
  GitHub Actions; revisión de los flujos de Gmail y de que la interfaz existente
  se conserve.

### Etapa 3 — Google Calendar

- **Incluye:** consultar y mostrar la información de calendario acordada dentro
  de la aplicación, con estados y textos en español.
- **No incluye:** Google Tasks, edición avanzada o administración de calendarios
  que no sea necesaria para el alcance aprobado, ni Gemini.
- **Verificación:** tests relevantes de los módulos afectados y
  `:app:assembleDebug` en GitHub Actions; revisión de los casos cubiertos y de la
  integración con la interfaz actual.

### Etapa 4 — Google Tasks

- **Incluye:** consultar y mostrar tareas de Google Tasks dentro de la
  aplicación, en español.
- **No incluye:** Calendar, Contacts, automatizaciones o funciones avanzadas de
  tareas que no se hayan aprobado, ni Gemini.
- **Verificación:** tests relevantes de los módulos afectados y
  `:app:assembleDebug` en GitHub Actions; revisión de la experiencia y de los
  permisos utilizados.

### Etapa 5 — Google Contacts

- **Incluye:** consultar y buscar contactos de Google desde los flujos de la
  aplicación que se acuerden, con interfaz en español.
- **No incluye:** modificar o borrar contactos, una agenda independiente ni
  funciones no aprobadas.
- **Verificación:** tests relevantes de los módulos afectados y
  `:app:assembleDebug` en GitHub Actions; revisión de las búsquedas, los datos
  mostrados y el alcance de acceso.

### Etapa 6 — Revisión de interfaz y español

- **Incluye:** comprobar que los nuevos flujos y estados estén traducidos al
  español y mantengan la interfaz actual de Gridlink Mail; corregir solo
  inconsistencias directamente relacionadas con las integraciones aprobadas.
- **No incluye:** rediseñar la aplicación, alterar flujos ajenos a este proyecto
  ni agregar servicios nuevos.
- **Verificación:** tests y ensamblado Android en GitHub Actions, más revisión
  manual de los flujos integrados y de la conservación de la interfaz antes de
  aceptar.

### Etapa 7 — Resúmenes de correos con Gemini

- **Incluye:** diseñar e implementar, con aprobación previa del alcance, resúmenes
  de correos mediante Gemini y controles claros para el usuario sobre el uso de
  sus datos.
- **No incluye:** resumir notificaciones de WhatsApp, enviar mensajes, entrenar
  modelos con datos del usuario ni habilitar procesamiento sin consentimiento.
- **Verificación:** tests relevantes, `:app:assembleDebug` y las verificaciones
  de privacidad aplicables en GitHub Actions; revisión del usuario de los
  controles, los datos transmitidos y los resultados antes de aceptar.

### Etapa 8 — Resúmenes de notificaciones de WhatsApp

- **Incluye:** evaluar e implementar, solo con autorización explícita del usuario,
  resúmenes de notificaciones de WhatsApp disponibles para Android y procesadas
  por Gemini, con controles para activar, desactivar y limitar su uso.
- **No incluye:** leer chats mediante APIs privadas, eludir los controles de
  Android o WhatsApp, enviar mensajes, ni acceder a notificaciones sin permiso.
- **Verificación:** tests relevantes y `:app:assembleDebug` en GitHub Actions;
  revisión del permiso de acceso a notificaciones, el manejo de datos y la
  experiencia en español antes de aceptar.

## Verificación y aceptación

El workflow de GitHub Actions `.github/workflows/ci.yml` ejecuta los tests
unitarios de `:core:jmap`, `:core:imap`, `:core:dav`, `:core:data` y `:app`, y
ensambla `:app:assembleDebug`. Cada etapa debe ampliar o ajustar las pruebas
relevantes a sus cambios y confirmar que sus jobs requeridos terminen
correctamente. Si una verificación necesaria no está cubierta por el workflow,
debe agregarse o explicarse en el PR antes de considerar la etapa lista.

Los checks verdes no sustituyen la revisión del usuario: cada etapa requiere su
revisión y aprobación antes de aceptarse. Los cambios se entregan en un PR en
borrador contra `proyecto/google-v2`; no se hace merge ni se inicia otra etapa
sin aprobación explícita.

## Dónde estamos

- **Etapa 1:** fusionada.
- **Etapa 1.5:** firma debug estable y Client ID configurable en CI; en revisión
  en un PR borrador dirigido a `proyecto/google-v2`.
- **Implementado:** flujo OAuth de Google con navegador y PKCE mediante AppAuth
  0.11.1; solicitud limitada a `openid`, `email` y `profile`; canje y renovación
  de tokens; almacenamiento cifrado con AES-GCM y Android Keystore; cierre de
  sesión local, cancelación y estados de error; acceso mínimo desde Cuentas.
- **Configuración pendiente fuera del código:**
  1. Crear el keystore debug fuera del repositorio y cargar en GitHub Actions
     los secretos `DEBUG_KEYSTORE_BASE64`, `DEBUG_KEYSTORE_PASSWORD`,
     `DEBUG_KEY_ALIAS` y `DEBUG_KEY_PASSWORD`. El keystore nunca debe subirse
     al repositorio y esta identidad debe usarse solo para builds debug, nunca
     para release ni publicación.
  2. Después de configurar esos secretos, obtener la SHA-1 del certificado
     debug estable y crear en Google Cloud un cliente OAuth Android para el
     paquete `app.gridlink` con esa huella. Configurar también la variable
     pública de GitHub Actions `GOOGLE_OAUTH_CLIENT_ID`.
  3. En Google Cloud Console, seleccionar o crear un proyecto y configurar la
     pantalla de consentimiento OAuth.
  4. Mientras la aplicación esté en pruebas, agregar como usuarios de prueba
     las cuentas Google que vayan a iniciar sesión.
  5. Para `-PtestApp`, registrar además `app.gridlink.test` con su certificado.
  6. Para builds locales, configurar el ID de cliente externamente como
     `googleOAuthClientId` en `~/.gradle/gradle.properties`, usando el ID que
     coincida con el paquete y certificado del build. No agregarlo al código ni
     al repositorio. No se necesita client secret.
     Sin Client ID, el scheme provisorio `app.gridlink.oauth` permite compilar,
     pero no completar el inicio de sesión. Al configurar Google Cloud, reemplazá
     el valor de `googleOAuthClientId` en ese único archivo por el Client ID
     correspondiente; Gradle deriva `com.googleusercontent.apps.<prefijo-del-client-id>`
     y publica el valor como `appAuthRedirectScheme` para el manifiesto y en
     `BuildConfig` para el código. No edites el scheme por separado en el
     manifiesto o en Kotlin.
- **Fuera de esta etapa:** Gmail, Calendar, Tasks y Contacts; no se solicitan
  sus permisos ni se accede a esos servicios.
- **Siguiente paso:** no iniciar la Etapa 2 sin aprobación explícita del usuario.
