# AutoScan OBD

Aplicativo web de diagnóstico OBD2 para adaptadores ELM327 (Bluetooth LE, Bluetooth comum e cabo USB), feito para o Toyota Etios.

- Sensores em tempo real e gravação em CSV
- Leitura e limpeza de códigos de falha, freeze frame e monitores de prontidão
- Computador de bordo com consumo estimado e registro de abastecimentos
- Funciona no Google Chrome / Edge (computador) e no Chrome do Android

**Abrir:** https://danielbarbosa13.github.io/autoscan-obd/

## App Android: duas versões, um código

| Versão | Para quê | Baixar |
|---|---|---|
| `celular` | App normal | [AutoScan-OBD.apk](https://github.com/DanielBarbosa13/autoscan-obd/releases/download/app-teste/AutoScan-OBD.apk) |
| `central` | Tela inicial (launcher) da multimídia, com o mesmo AutoScan dentro | [AutoScan-Launcher.apk](https://github.com/DanielBarbosa13/autoscan-obd/releases/download/app-central/AutoScan-Launcher.apk) |

Melhorias no `index.html` e em `app/android/app/src/main` entram nas duas. Só a tela inicial da multimídia fica em `app/android/app/src/central`.

> A leitura de códigos não substitui o diagnóstico mecânico.
