@template web/index.html as renderIndexBody(config: AppConfig)
@template web/detail.html as renderDetailBody(config: AppConfig)
@asset web/styles.css as renderStylesCss
@template web/app.js as renderAppJs(seedJson: string)

# Flight Control UI Assets

File-backed browser assets for the native Formosa flight control system.
