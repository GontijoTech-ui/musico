# Bases (MVP etapa 1) — sem PC

## Compilar pelo celular (GitHub Actions)
1. Crie um repositório no GitHub e envie o conteúdo desta pasta (inclusive .github/).
2. Aba Actions > "Build APK" > Run workflow. Ao terminar, baixe o artefato
   "Bases-debug-apk" (zip com o app-debug.apk) e instale.

## Modelo
Baixe htdemucs_fp16weights.onnx (166 MB) ou htdemucs.onnx (316 MB) de
https://huggingface.co/StemSplitio/htdemucs-onnx e, no app, toque em
"Escolher modelo". Ele é copiado para o armazenamento do app (só uma vez).

## Uso
"Importar e separar" -> gera drums/bass/other/vocals.wav em filesDir/songs/<id>/.
Se o som sair estranho, mude NORMALIZE_INPUT em SeparationEngine.kt.
