# Place optional quantized LiteRT (.tflite) models here:
#   - deghost.tflite  (or segmenter.tflite): static vs moving subject mask (256x256 RGB -> float mask)
#   - denoiser.tflite : optional post-stack high-ISO denoiser (triggered when avg ISO >= 800)
# If omitted, AiMergeEngine gracefully falls back to pure sensor-guided OpenCV C++ stacking.
