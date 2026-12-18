# A photo becomes a request

A person photographs a paper register (udhaar book, fee register, attendance) or a hand-drawn screen, and the model on the phone writes a request for the app that would do the same job. The text goes into the request field to be read and edited; no job starts by itself.

## Can the phone's model read a photo? (found 18 Dec 2026, before building)

Yes on paper, from three sources. Nothing had run on a phone yet; `PhotoReadTest` in androidTest is the first real proof.

- **The library.** LiteRT-LM 0.20.1 (`litertlm-android-0.20.1.aar`, read with `javap`) has `Content.ImageBytes(ByteArray)` and `Content.ImageFile(path)`, `Contents.of(vararg Content)`, `Conversation.sendMessageAsync(Contents)`, `EngineConfig(visionBackend, maxNumImages)`, and `ModelInfo.from(path)` with `inputModalities().vision` and `supportedBackends(Modality.VISION)`. Its native library carries stb_image (`StbImagePreprocessor`, "bad JPEG", "bad png sig"), so JPEG and PNG bytes are decoded on the phone.
- **The model files.** Both `.litertlm` files the app downloads (container 1.9.0; SHA-256 equal to `LocalModels.E2B` and `E4B`) list the sections `tf_lite_vision_encoder` (prefers fp16), `tf_lite_vision_adapter` (backend constraint cpu) and `tf_lite_end_of_vision`, beside the audio ones. The vision part is loaded only when an engine is created with a vision backend.
- **Google's docs and samples.** The LiteRT-LM Android guide (https://developers.google.com/edge/litert-lm/android, and the Kotlin getting-started page in github.com/google-ai-edge/LiteRT-LM) sets `visionBackend = Backend.GPU()` and sends `Contents.of(Content.ImageFile(...), Content.Text(...))`; it says this works only with multimodal models. The AI Edge Gallery (`LlmChatModelHelper.kt`) sets a vision backend only when images are on and sends `Content.ImageBytes`. The model card (huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) says vision and audio models load on demand.

## How it works

- Home has a camera button beside the microphone. It asks for the camera permission (Toli declares it, so the system camera refuses without it), takes a full-size photo with the system camera into the app's cache, turns it upright, shrinks it to 1024 pixels on the long side and sends it as JPEG.
- `LocalModel.readImage` waits its turn like any generation, unloads the text engine (two copies never fit), and runs a short-lived engine with the vision backend: the GPU first where the phone's GPU check passed, otherwise the CPU first, the other one if that cannot load or read the photo, limited to the backends the model file names for vision. Greedy decoding.
- The fixed prompt (`core/.../agent/PhotoRequest.kt`) asks for 2 to 4 sentences in the app's language, naming the columns it can read, never copying people's names, phone numbers or amounts, or the single word NONE when there is no register or sketch. The answer is cleaned (labels, quotes, bullets, length cut at a sentence end) and appended to the request field.
- Without the phone's own model, the button says so in one line and opens no camera. A model or library that cannot take images says that.

## Costs and limits

- One photo loads the model with its vision part and frees it afterwards: a load each time, and a job running on the same phone reloads its text engine after the photo.
- Handwriting, Hindi registers and dim photos are untested; the androidTest uses a printed register.
- If a later phone cannot read photos on the device, the other routes are a cloud vision model through the OpenAI-compatible endpoint (an `image_url` part in the user message, about a day) or a newer LiteRT-LM release.
