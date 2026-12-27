# Instrucciones permanentes del proyecto

- Responder y documentar en español.
- Trabajar de a una etapa por vez, siguiendo `docs/PLAN.md`.
- Nunca avanzar a la etapa siguiente sin la aprobación explícita del usuario.
- Nunca hacer merge a `main` ni a otra rama sin la aprobación explícita del
  usuario.
- Entregar cada etapa en un pull request en borrador hacia
  `proyecto/google-v2`.
- No cambiar versiones de Gradle, Android Gradle Plugin ni dependencias salvo
  que sea indispensable. Antes de hacerlo, explicar al usuario por qué es
  necesario y esperar su aprobación.
- Mantener la interfaz actual de Gridlink Mail; no rediseñarla como parte de las
  integraciones.
- Al terminar cada tarea, actualizar la sección **Dónde estamos** de
  `docs/PLAN.md` para reflejar el estado real.
- Si el entorno no puede ejecutar Gradle, decirlo claramente y dejar la
  verificación correspondiente a GitHub Actions. No quedarse colgado reintentando
  ejecutar Gradle.
