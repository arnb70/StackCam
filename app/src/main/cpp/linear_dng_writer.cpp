#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>
#include <algorithm>
#include <android/log.h>
#include <jni.h>
#include <opencv2/opencv.hpp>

#define DNG_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LinearDngWriter", __VA_ARGS__)
#define DNG_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "LinearDngWriter", __VA_ARGS__)

namespace {

inline void writeU16(std::vector<uint8_t>& buf, uint16_t v) {
    buf.push_back(static_cast<uint8_t>(v & 0xFF));
    buf.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
}

inline void writeU32(std::vector<uint8_t>& buf, uint32_t v) {
    buf.push_back(static_cast<uint8_t>(v & 0xFF));
    buf.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
    buf.push_back(static_cast<uint8_t>((v >> 16) & 0xFF));
    buf.push_back(static_cast<uint8_t>((v >> 24) & 0xFF));
}

inline void patchU32(std::vector<uint8_t>& buf, size_t offset, uint32_t v) {
    buf[offset]     = static_cast<uint8_t>(v & 0xFF);
    buf[offset + 1] = static_cast<uint8_t>((v >> 8) & 0xFF);
    buf[offset + 2] = static_cast<uint8_t>((v >> 16) & 0xFF);
    buf[offset + 3] = static_cast<uint8_t>((v >> 24) & 0xFF);
}

struct IfdEntry {
    uint16_t tag;
    uint16_t type;      // 1=BYTE, 2=ASCII, 3=SHORT, 4=LONG, 5=RATIONAL, 10=SRATIONAL
    uint32_t count;
    uint32_t valueOrOffset;
};

static void writeIfdEntry(std::vector<uint8_t>& buf, const IfdEntry& e) {
    writeU16(buf, e.tag);
    writeU16(buf, e.type);
    writeU32(buf, e.count);
    writeU32(buf, e.valueOrOffset);
}

static bool writeLinearDng16(
    const cv::Mat& bgrImage,
    const std::string& outputPath,
    const std::string& cameraModel,
    uint16_t orientationTag
) {
    if (bgrImage.empty() || bgrImage.channels() != 3) {
        DNG_LOGE("Invalid input mat for DNG write");
        return false;
    }

    const uint32_t width = static_cast<uint32_t>(bgrImage.cols);
    const uint32_t height = static_cast<uint32_t>(bgrImage.rows);
    const uint32_t pixelBytes = width * height * 3 * 2; // 16-bit RGB

    // Build header + IFD0 (16 sorted TIFF/DNG 1.4 tags)
    std::vector<uint8_t> header;
    header.reserve(512);
    header.push_back('I'); header.push_back('I'); // Little-endian
    writeU16(header, 42);                         // TIFF magic
    writeU32(header, 8);                          // IFD0 offset

    const uint16_t numTags = 16;
    writeU16(header, numTags);
    const size_t ifdStart = header.size();
    header.resize(ifdStart + numTags * 12 + 4, 0);

    auto appendData = [&](const void* ptr, size_t n) -> uint32_t {
        uint32_t off = static_cast<uint32_t>(header.size());
        const auto* bytes = static_cast<const uint8_t*>(ptr);
        header.insert(header.end(), bytes, bytes + n);
        if (header.size() & 1) header.push_back(0);
        return off;
    };

    // Extra payload arrays
    uint16_t bitsPerSample[3] = {16, 16, 16};
    uint32_t bpsOff = appendData(bitsPerSample, sizeof(bitsPerSample));

    std::string model = cameraModel.empty() ? "StackCam LinearRaw" : cameraModel;
    model.push_back('\0');
    uint32_t modelOff = appendData(model.data(), model.size());

    // Identity-like sRGB -> XYZ D65 ColorMatrix1 (SRATIONAL x 9)
    int32_t colorMatrix1[18] = {
         4124, 10000,  3576, 10000,  1805, 10000,
         2126, 10000,  7152, 10000,   722, 10000,
          193, 10000,  1192, 10000,  9505, 10000
    };
    uint32_t cmOff = appendData(colorMatrix1, sizeof(colorMatrix1));

    // AsShotNeutral [1, 1, 1] (RATIONAL x 3)
    uint32_t neutral[6] = {1, 1, 1, 1, 1, 1};
    uint32_t neutralOff = appendData(neutral, sizeof(neutral));

    uint32_t whiteLevel[3] = {65535, 65535, 65535};
    uint32_t wlOff = appendData(whiteLevel, sizeof(whiteLevel));

    // Align pixel strip start to 4 bytes
    while (header.size() & 3) header.push_back(0);
    const uint32_t stripOffset = static_cast<uint32_t>(header.size());

    // Populate tags strictly in ascending numeric tag order
    std::vector<IfdEntry> entries = {
        {254,   4, 1, 0},                    // NewSubfileType (full-res)
        {256,   4, 1, width},                // ImageWidth
        {257,   4, 1, height},               // ImageLength
        {258,   3, 3, bpsOff},               // BitsPerSample [16,16,16]
        {259,   3, 1, 1},                    // Compression (uncompressed)
        {262,   3, 1, 34892},                // PhotometricInterpretation (LinearRaw)
        {273,   4, 1, stripOffset},          // StripOffsets
        {274,   3, 1, orientationTag},       // Orientation
        {277,   3, 1, 3},                    // SamplesPerPixel
        {278,   4, 1, height},               // RowsPerStrip
        {279,   4, 1, pixelBytes},           // StripByteCounts
        {50706, 1, 4, 0x00000401},           // DNGVersion [1,4,0,0]
        {50708, 2, static_cast<uint32_t>(model.size()), modelOff}, // UniqueCameraModel
        {50717, 4, 3, wlOff},                // WhiteLevel
        {50721, 10, 9, cmOff},               // ColorMatrix1
        {50728, 5, 3, neutralOff},           // AsShotNeutral
    };

    for (size_t i = 0; i < entries.size(); ++i) {
        size_t pos = ifdStart + i * 12;
        header[pos]     = static_cast<uint8_t>(entries[i].tag & 0xFF);
        header[pos + 1] = static_cast<uint8_t>((entries[i].tag >> 8) & 0xFF);
        header[pos + 2] = static_cast<uint8_t>(entries[i].type & 0xFF);
        header[pos + 3] = static_cast<uint8_t>((entries[i].type >> 8) & 0xFF);
        patchU32(header, pos + 4, entries[i].count);
        patchU32(header, pos + 8, entries[i].valueOrOffset);
    }

    FILE* fp = std::fopen(outputPath.c_str(), "wb");
    if (!fp) {
        DNG_LOGE("Failed to open %s for DNG output", outputPath.c_str());
        return false;
    }

    bool ok = std::fwrite(header.data(), 1, header.size(), fp) == header.size();
    std::vector<uint16_t> rowBuf(width * 3);
    for (uint32_t y = 0; y < height && ok; ++y) {
        const uint8_t* src = bgrImage.ptr<uint8_t>(static_cast<int>(y));
        for (uint32_t x = 0; x < width; ++x) {
            // Convert sRGB 8-bit BGR -> approximate linear 16-bit RGB
            const uint8_t b = src[x * 3];
            const uint8_t g = src[x * 3 + 1];
            const uint8_t r = src[x * 3 + 2];
            rowBuf[x * 3]     = static_cast<uint16_t>(std::min(65535, (static_cast<int>(r) * static_cast<int>(r) * 65535) / 65025));
            rowBuf[x * 3 + 1] = static_cast<uint16_t>(std::min(65535, (static_cast<int>(g) * static_cast<int>(g) * 65535) / 65025));
            rowBuf[x * 3 + 2] = static_cast<uint16_t>(std::min(65535, (static_cast<int>(b) * static_cast<int>(b) * 65535) / 65025));
        }
        ok = std::fwrite(rowBuf.data(), sizeof(uint16_t), rowBuf.size(), fp) == rowBuf.size();
    }
    std::fclose(fp);
    if (ok) {
        DNG_LOGI("Wrote 16-bit LinearRaw DNG: %s (%ux%u)", outputPath.c_str(), width, height);
    }
    return ok;
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_arnab_stackcam_NativeStacker_writeLinearDngFromJpeg(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jpegPathJ,
    jstring outputDngPathJ,
    jstring cameraModelJ,
    jint orientationDeg
) {
    const char* jpegPath = env->GetStringUTFChars(jpegPathJ, nullptr);
    const char* outPath = env->GetStringUTFChars(outputDngPathJ, nullptr);
    const char* model = cameraModelJ ? env->GetStringUTFChars(cameraModelJ, nullptr) : nullptr;

    cv::Mat img = cv::imread(jpegPath, cv::IMREAD_COLOR);
    uint16_t orientTag = 1;
    switch (((orientationDeg % 360) + 360) % 360) {
        case 90: orientTag = 6; break;
        case 180: orientTag = 3; break;
        case 270: orientTag = 8; break;
        default: orientTag = 1; break;
    }
    bool result = writeLinearDng16(img, outPath, model ? model : "StackCam", orientTag);

    env->ReleaseStringUTFChars(jpegPathJ, jpegPath);
    env->ReleaseStringUTFChars(outputDngPathJ, outPath);
    if (model) env->ReleaseStringUTFChars(cameraModelJ, model);
    return result ? JNI_TRUE : JNI_FALSE;
}
