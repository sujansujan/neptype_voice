# Third-Party Licenses & Attribution

NepType Voice builds on the following open-source projects and open-weight models:

1. **Indic-Transcribe-Flex** (`bodhan-ai/indic-transcribe-flex`)
   - Authors: Bodhan AI / AI4Bharat (based on NVIDIA Canary-1B-v2)
   - License: Indic Open Model License v1.0
   - Source: https://huggingface.co/bodhan-ai/indic-transcribe-flex
   - Community GGUF conversion: https://huggingface.co/TheAnimatrix/indic-transcribe-flex-gguf

2. **AI4Bharat Cadence-Fast** (`ai4bharat/Cadence-Fast`)
   - Authors: AI4Bharat (distilled bidirectional Gemma-3-270M punctuation restoration model)
   - License: MIT License (subject to upstream Google Gemma Terms of Use)
   - Source: https://huggingface.co/ai4bharat/Cadence-Fast
   - Bundled in release APKs as a quantized Q8_0 GGUF converted via `scripts/convert_cadence_gguf.py`.

3. **transcribe.cpp** (`handy-computer/transcribe.cpp`)
   - Authors: Handy Computer & contributors
   - License: MIT License
   - Source: https://github.com/handy-computer/transcribe.cpp
   - Indic-Transcribe-Flex 10-slot Canary prompt patch (`patches/indic-canary.patch`) adapted from `TheAnimatrix/transcribe.cpp` (`indic-canary` branch).

4. **ggml** (`ggml-org/ggml`)
   - Authors: Georgi Gerganov & ggml contributors
   - License: MIT License
   - Source: https://github.com/ggml-org/ggml
