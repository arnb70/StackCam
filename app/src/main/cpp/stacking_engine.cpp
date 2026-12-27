#include <jni.h>
#include <android/log.h>
#include <opencv2/opencv.hpp>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <fstream>
#include <string>
#include <vector>

#define LOG_TAG "StackCamNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

using Clock = std::chrono::steady_clock;

long long elapsedMs(const Clock::time_point& start) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - start).count();
}

std::string jstringToStdString(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        return {};
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

std::vector<std::string> jstringArrayToVector(JNIEnv* env, jobjectArray array) {
    std::vector<std::string> out;
    if (array == nullptr) {
        return out;
    }
    const jsize count = env->GetArrayLength(array);
    out.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(array, i));
        out.push_back(jstringToStdString(env, item));
        if (item != nullptr) {
            env->DeleteLocalRef(item);
        }
    }
    return out;
}

std::vector<float> jfloatArrayToVector(JNIEnv* env, jfloatArray array) {
    std::vector<float> out;
    if (array == nullptr) {
        return out;
    }
    const jsize len = env->GetArrayLength(array);
    if (len <= 0) {
        return out;
    }
    out.resize(static_cast<size_t>(len));
    env->GetFloatArrayRegion(array, 0, len, out.data());
    return out;
}

bool copyFileBinary(const std::string& srcPath, const std::string& dstPath) {
    std::ifstream src(srcPath, std::ios::binary);
    if (!src.is_open()) return false;
    std::ofstream dst(dstPath, std::ios::binary | std::ios::trunc);
    if (!dst.is_open()) return false;
    dst << src.rdbuf();
    return dst.good();
}

bool saveJpeg96(const std::string& outputPath, const cv::Mat& bgrU8) {
    std::vector<int> params = {cv::IMWRITE_JPEG_QUALITY, 96};
    return cv::imwrite(outputPath, bgrU8, params);
}

std::vector<cv::Mat> loadFrames(const std::vector<std::string>& paths, cv::Size& outRefSize) {
    std::vector<cv::Mat> frames;
    frames.reserve(paths.size());

    for (size_t i = 0; i < paths.size(); ++i) {
        cv::Mat img = cv::imread(paths[i], cv::IMREAD_COLOR);
        if (img.empty()) {
            LOGE("Failed to load frame[%zu]: %s", i, paths[i].c_str());
            continue;
        }
        frames.push_back(std::move(img));
    }

    if (frames.empty()) return frames;

    const size_t refIdx = frames.size() / 2;
    outRefSize = frames[refIdx].size();

    for (size_t i = 0; i < frames.size(); ++i) {
        if (frames[i].size() != outRefSize) {
            cv::Mat resized;
            cv::resize(frames[i], resized, outRefSize, 0, 0, cv::INTER_LINEAR);
            frames[i] = std::move(resized);
        }
    }
    return frames;
}

float computeMotionQualityWeight(float shakeRadPerSec) {
    if (!std::isfinite(shakeRadPerSec) || shakeRadPerSec <= 0.0f) return 1.0f;
    const float ratio = shakeRadPerSec / 0.12f;
    const float w = 1.0f / (1.0f + ratio * ratio);
    return std::max(0.25f, std::min(1.0f, w));
}

bool isValidHomography(const cv::Mat& h, const cv::Size& fullSize) {
    if (h.empty() || h.rows != 3 || h.cols != 3) return false;
    for (int r = 0; r < 3; ++r) {
        for (int c = 0; c < 3; ++c) {
            if (!std::isfinite(h.at<double>(r, c))) return false;
        }
    }
    // Reject near-identity or excessively large warps (>8% of frame size).
    const double shiftNorm = std::hypot(h.at<double>(0, 2), h.at<double>(1, 2));
    const double maxShift = 0.08 * std::min(fullSize.width, fullSize.height);
    if (shiftNorm > maxShift) return false;

    const double rotDiff = std::abs(h.at<double>(0, 0) - 1.0) + std::abs(h.at<double>(0, 1)) +
                           std::abs(h.at<double>(1, 0)) + std::abs(h.at<double>(1, 1) - 1.0);
    if (rotDiff > 0.25) return false;
    return shiftNorm > 0.3 || rotDiff > 1e-4;
}

/**
 * Applies the 3D gyroscope pure-rotation homography (H = K * R_rel * K^-1) ONLY when
 * it is strictly bounded AND clearly lowers alignment error (MAD <= 0.96 * orig).
 */
cv::Mat applyImuHomographyWithGuard(
    const cv::Mat& refGraySmall,
    double smallScale,
    const cv::Mat& targetBgr,
    const float* hData9
) {
    if (hData9 == nullptr) return targetBgr;

    cv::Mat hFull(3, 3, CV_64F);
    for (int r = 0; r < 3; ++r) {
        for (int c = 0; c < 3; ++c) {
            hFull.at<double>(r, c) = static_cast<double>(hData9[r * 3 + c]);
        }
    }
    if (!isValidHomography(hFull, targetBgr.size())) {
        return targetBgr;
    }

    cv::Mat s = (cv::Mat_<double>(3, 3) <<
        smallScale, 0.0, 0.0,
        0.0, smallScale, 0.0,
        0.0, 0.0, 1.0);
    cv::Mat sInv = (cv::Mat_<double>(3, 3) <<
        1.0 / smallScale, 0.0, 0.0,
        0.0, 1.0 / smallScale, 0.0,
        0.0, 0.0, 1.0);
    cv::Mat hSmall = s * hFull * sInv;

    cv::Mat targetGray, targetSmall, warpedSmall;
    cv::cvtColor(targetBgr, targetGray, cv::COLOR_BGR2GRAY);
    cv::resize(targetGray, targetSmall, refGraySmall.size(), 0, 0, cv::INTER_AREA);
    targetGray.release();

    cv::warpPerspective(
        targetSmall,
        warpedSmall,
        hSmall,
        refGraySmall.size(),
        cv::INTER_LINEAR,
        cv::BORDER_REPLICATE
    );

    const int marginX = refGraySmall.cols / 8;
    const int marginY = refGraySmall.rows / 8;
    const cv::Rect roi(marginX, marginY, refGraySmall.cols - 2 * marginX, refGraySmall.rows - 2 * marginY);

    cv::Mat diffOrig, diffWarp;
    cv::absdiff(refGraySmall(roi), targetSmall(roi), diffOrig);
    cv::absdiff(refGraySmall(roi), warpedSmall(roi), diffWarp);
    const double errOrig = cv::mean(diffOrig)[0];
    const double errWarp = cv::mean(diffWarp)[0];

    targetSmall.release();
    warpedSmall.release();

    // Only apply IMU warp if it strictly improves image alignment by at least 4%.
    if (errWarp < errOrig * 0.96) {
        cv::Mat warpedFull;
        cv::warpPerspective(
            targetBgr,
            warpedFull,
            hFull,
            targetBgr.size(),
            cv::INTER_LINEAR,
            cv::BORDER_REPLICATE
        );
        LOGI("[IMU] Applied gyro warp: MAD %.2f -> %.2f", errOrig, errWarp);
        return warpedFull;
    }

    LOGI("[IMU] Skipped gyro warp: MAD %.2f -> %.2f", errOrig, errWarp);
    return targetBgr;
}

/**
 * Tight, bounded affine alignment (translation + small rotation + small focus-breathing scale).
 * Rejects extreme shifts (>6% of min dimension) so moving objects/screens never tear the image
 * or create giant BORDER_REPLICATE streaks.
 */
cv::Mat alignFrameWithOrbBounded(
    const cv::Mat& refGraySmall,
    const std::vector<cv::KeyPoint>& refKeypoints,
    const cv::Mat& refDescriptors,
    const cv::Mat& targetBgr,
    double scaleFactor,
    const cv::Ptr<cv::ORB>& orb,
    const cv::Ptr<cv::BFMatcher>& matcher
) {
    cv::Mat targetGray;
    cv::cvtColor(targetBgr, targetGray, cv::COLOR_BGR2GRAY);

    cv::Mat targetGraySmall;
    if (scaleFactor < 0.999) {
        cv::resize(targetGray, targetGraySmall, refGraySmall.size(), 0, 0, cv::INTER_AREA);
    } else {
        targetGraySmall = targetGray;
    }
    targetGray.release();

    std::vector<cv::KeyPoint> targetKeypoints;
    cv::Mat targetDescriptors;
    orb->detectAndCompute(targetGraySmall, cv::noArray(), targetKeypoints, targetDescriptors);
    targetGraySmall.release();

    if (refDescriptors.empty() || targetDescriptors.empty() ||
        refKeypoints.size() < 12 || targetKeypoints.size() < 12) {
        return targetBgr.clone();
    }

    std::vector<std::vector<cv::DMatch>> knnMatches;
    matcher->knnMatch(targetDescriptors, refDescriptors, knnMatches, 2);
    targetDescriptors.release();

    std::vector<cv::Point2f> srcPts;
    std::vector<cv::Point2f> dstPts;
    srcPts.reserve(knnMatches.size());
    dstPts.reserve(knnMatches.size());

    constexpr float kLoweRatio = 0.72f;
    for (const auto& pair : knnMatches) {
        if (pair.size() == 2 && pair[0].distance < kLoweRatio * pair[1].distance) {
            srcPts.push_back(targetKeypoints[pair[0].queryIdx].pt);
            dstPts.push_back(refKeypoints[pair[0].trainIdx].pt);
        }
    }

    if (srcPts.size() < 16) {
        LOGI("[Align] Skipped: only %zu good matches", srcPts.size());
        return targetBgr.clone();
    }

    cv::Mat inlierMask;
    cv::Mat affineSmall = cv::estimateAffinePartial2D(srcPts, dstPts, inlierMask, cv::RANSAC, 3.0);
    if (affineSmall.empty()) return targetBgr.clone();

    const int inliers = inlierMask.empty() ? 0 : cv::countNonZero(inlierMask);
    if (inliers < 16) {
        LOGI("[Align] Skipped: too few inliers (%d)", inliers);
        return targetBgr.clone();
    }

    const double a00 = affineSmall.at<double>(0, 0);
    const double a10 = affineSmall.at<double>(1, 0);
    const double estScale = std::hypot(a00, a10);
    const double estAngleDeg = std::abs(std::atan2(a10, a00) * 180.0 / CV_PI);

    cv::Mat affineFull = affineSmall.clone();
    if (scaleFactor < 0.999) {
        affineFull.at<double>(0, 2) /= scaleFactor;
        affineFull.at<double>(1, 2) /= scaleFactor;
    }

    const double tx = affineFull.at<double>(0, 2);
    const double ty = affineFull.at<double>(1, 2);
    const double shiftNorm = std::hypot(tx, ty);
    const double maxAllowedShift = 0.06 * std::min(targetBgr.cols, targetBgr.rows);

    if (estScale < 0.92 || estScale > 1.08 || estAngleDeg > 4.0 || shiftNorm > maxAllowedShift) {
        LOGI("[Align] Rejected wild transform: scale=%.3f angle=%.2fdeg shift=%.1fpx (max=%.1f)",
             estScale, estAngleDeg, shiftNorm, maxAllowedShift);
        return targetBgr.clone();
    }

    cv::Mat aligned;
    cv::warpAffine(
        targetBgr,
        aligned,
        affineFull,
        targetBgr.size(),
        cv::INTER_LINEAR,
        cv::BORDER_REPLICATE
    );

    LOGI("[Align] Applied affine: inliers=%d scale=%.3f angle=%.2fdeg shift=(%.1f,%.1f)",
         inliers, estScale, estAngleDeg, tx, ty);
    return aligned;
}

cv::Mat multiplyMask3C(const cv::Mat& img3F, const cv::Mat& mask1F) {
    cv::Mat mask3F;
    cv::Mat channels[3] = {mask1F, mask1F, mask1F};
    cv::merge(channels, 3, mask3F);
    return img3F.mul(mask3F);
}

std::vector<cv::Mat> buildGaussianPyramid(const cv::Mat& base, int levels) {
    std::vector<cv::Mat> pyr;
    pyr.reserve(static_cast<size_t>(levels));
    pyr.push_back(base.clone());
    for (int i = 1; i < levels; ++i) {
        cv::Mat down;
        cv::pyrDown(pyr.back(), down);
        pyr.push_back(std::move(down));
    }
    return pyr;
}

std::vector<cv::Mat> buildLaplacianPyramidSafe(const cv::Mat& baseFloat3, int levels) {
    std::vector<cv::Mat> gauss = buildGaussianPyramid(baseFloat3, levels);
    std::vector<cv::Mat> lap;
    lap.reserve(static_cast<size_t>(levels));

    for (int i = 0; i < levels - 1; ++i) {
        cv::Mat up;
        cv::pyrUp(gauss[i + 1], up, cv::Size(gauss[i].cols, gauss[i].rows));
        cv::Mat diff = gauss[i] - up;
        lap.push_back(std::move(diff));
    }
    // Coarsest residual level
    lap.push_back(std::move(gauss.back()));
    return lap;
}

cv::Mat reconstructLaplacianPyramidSafe(const std::vector<cv::Mat>& lapPyr) {
    cv::Mat current = lapPyr.back().clone();
    for (int i = static_cast<int>(lapPyr.size()) - 2; i >= 0; --i) {
        cv::Mat up;
        cv::pyrUp(current, up, cv::Size(lapPyr[i].cols, lapPyr[i].rows));
        current = up + lapPyr[i];
    }
    return current;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_arnab_stackcam_NativeStacker_alignAndFocusStack(
    JNIEnv* env,
    jobject /* thiz */,
    jobjectArray imagePaths,
    jstring outputPath,
    jfloatArray imuHomographiesArray,
    jfloatArray shakeScoresArray,
    jfloatArray frameWeightsArray,
    jstring deghostMaskPathJni
) {
    const auto tTotal = Clock::now();
    try {
        const std::vector<std::string> paths = jstringArrayToVector(env, imagePaths);
        const std::string outPath = jstringToStdString(env, outputPath);
        const std::vector<float> imuH = jfloatArrayToVector(env, imuHomographiesArray);
        const std::vector<float> shakeScores = jfloatArrayToVector(env, shakeScoresArray);
        const std::vector<float> frameWeights = jfloatArrayToVector(env, frameWeightsArray);
        const std::string deghostMaskPath = jstringToStdString(env, deghostMaskPathJni);

        if (paths.empty() || outPath.empty()) return JNI_FALSE;
        if (paths.size() == 1) return copyFileBinary(paths[0], outPath) ? JNI_TRUE : JNI_FALSE;

        // 1. Load images
        const auto tLoad = Clock::now();
        cv::Size refSize;
        std::vector<cv::Mat> frames = loadFrames(paths, refSize);
        LOGI("[FocusStack] load: %zu frames (%dx%d) in %lld ms",
             frames.size(), refSize.width, refSize.height, elapsedMs(tLoad));

        if (frames.empty()) return JNI_FALSE;
        if (frames.size() == 1) return saveJpeg96(outPath, frames[0]) ? JNI_TRUE : JNI_FALSE;

        const size_t refIdx = frames.size() / 2;
        const bool hasImu = (imuH.size() == frames.size() * 9);
        const bool hasShake = (shakeScores.size() == frames.size());
        const bool hasFrameWeights = (frameWeights.size() == frames.size());

        size_t bestRefIdx = refIdx;
        if (hasFrameWeights) {
            float bestW = -1.0f;
            for (size_t i = 0; i < frames.size(); ++i) {
                if (frameWeights[i] > bestW) {
                    bestW = frameWeights[i];
                    bestRefIdx = i;
                }
            }
        }

        // 2. Bounded IMU pre-warp + bounded ORB affine alignment
        const auto tAlign = Clock::now();
        constexpr int kMaxImuCheckWidth = 640;
        const double imuScale = (refSize.width > kMaxImuCheckWidth)
            ? static_cast<double>(kMaxImuCheckWidth) / static_cast<double>(refSize.width)
            : 1.0;

        constexpr int kMaxAlignWidth = 1280;
        const double scaleFactor = (refSize.width > kMaxAlignWidth)
            ? static_cast<double>(kMaxAlignWidth) / static_cast<double>(refSize.width)
            : 1.0;

        cv::Mat refGray;
        cv::cvtColor(frames[refIdx], refGray, cv::COLOR_BGR2GRAY);
        cv::Mat refGrayImu, refGraySmall;
        cv::resize(refGray, refGrayImu, cv::Size(), imuScale, imuScale, cv::INTER_AREA);
        if (scaleFactor < 0.999) {
            cv::resize(refGray, refGraySmall, cv::Size(), scaleFactor, scaleFactor, cv::INTER_AREA);
        } else {
            refGraySmall = refGray;
        }
        refGray.release();

        cv::Ptr<cv::ORB> orb = cv::ORB::create(1500);
        cv::Ptr<cv::BFMatcher> matcher = cv::BFMatcher::create(cv::NORM_HAMMING, false);
        std::vector<cv::KeyPoint> refKeypoints;
        cv::Mat refDescriptors;
        orb->detectAndCompute(refGraySmall, cv::noArray(), refKeypoints, refDescriptors);

        for (size_t i = 0; i < frames.size(); ++i) {
            if (i == refIdx) continue;
            cv::Mat stage = frames[i];
            if (hasImu) {
                stage = applyImuHomographyWithGuard(refGrayImu, imuScale, stage, &imuH[i * 9]);
            }
            frames[i] = alignFrameWithOrbBounded(
                refGraySmall, refKeypoints, refDescriptors,
                stage, scaleFactor, orb, matcher
            );
        }
        refGrayImu.release();
        refGraySmall.release();
        refDescriptors.release();
        refKeypoints.clear();
        LOGI("[FocusStack] align: %lld ms", elapsedMs(tAlign));

        // 3. Dynamic pyramid depth + half-res adaptive flat-region confidence blending
        const auto tMerge = Clock::now();
        const size_t nFrames = frames.size();

        int kPyramidLevels = 4;
        while (kPyramidLevels < 6 &&
               (std::min(refSize.width, refSize.height) >> kPyramidLevels) >= 64) {
            ++kPyramidLevels;
        }

        // 3a. Half-resolution (0.5x) noise-suppressed sharpness maps
        const cv::Size scoreSize(std::max(1, refSize.width / 2), std::max(1, refSize.height / 2));
        std::vector<cv::Mat> scoreMaps(nFrames);
        cv::Mat maxScore(scoreSize, CV_32F, cv::Scalar(-1.0f));
        cv::Mat minScore(scoreSize, CV_32F, cv::Scalar(1e30f));

        for (size_t i = 0; i < nFrames; ++i) {
            const float motionW = hasShake ? computeMotionQualityWeight(shakeScores[i]) : 1.0f;
            const float sensorW = hasFrameWeights ? std::max(0.25f, frameWeights[i]) : 1.0f;

            cv::Mat gray, grayHalf, lap, lapAbs, scoreMap;
            cv::cvtColor(frames[i], gray, cv::COLOR_BGR2GRAY);
            cv::resize(gray, grayHalf, scoreSize, 0, 0, cv::INTER_AREA);
            gray.release();

            cv::GaussianBlur(grayHalf, grayHalf, cv::Size(5, 5), 1.5);
            cv::Laplacian(grayHalf, lap, CV_32F, 3);
            grayHalf.release();

            lapAbs = cv::abs(lap);
            lap.release();
            cv::GaussianBlur(lapAbs, scoreMap, cv::Size(21, 21), 5.0);
            lapAbs.release();

            const float prior = motionW * sensorW;
            if (prior < 0.999f) {
                scoreMap *= prior;
            }

            cv::max(maxScore, scoreMap, maxScore);
            cv::min(minScore, scoreMap, minScore);
            scoreMaps[i] = std::move(scoreMap);
        }

        // Estimate 90th-percentile scene sharpness on a fast strided sample for adaptive thresholds
        std::vector<float> sampledScores;
        constexpr int kSampleStep = 4;
        sampledScores.reserve(
            static_cast<size_t>((scoreSize.height / kSampleStep + 1) *
                                (scoreSize.width / kSampleStep + 1))
        );
        for (int y = 0; y < scoreSize.height; y += kSampleStep) {
            const float* row = maxScore.ptr<float>(y);
            for (int x = 0; x < scoreSize.width; x += kSampleStep) {
                sampledScores.push_back(row[x]);
            }
        }
        float p90Score = 1.0f;
        if (!sampledScores.empty()) {
            const size_t p90Idx = std::min(
                sampledScores.size() - 1,
                static_cast<size_t>(sampledScores.size() * 0.90)
            );
            std::nth_element(
                sampledScores.begin(),
                sampledScores.begin() + static_cast<std::ptrdiff_t>(p90Idx),
                sampledScores.end()
            );
            p90Score = sampledScores[p90Idx];
        }
        sampledScores.clear();

        // Scene-adaptive noise floor, flat-contrast threshold, and softmax temperature
        const float noiseFloor = std::max(1.0f, 0.08f * p90Score);
        const float flatContrastThreshold = std::max(0.5f, 0.04f * p90Score);
        const float softmaxTemp = std::max(0.5f, 0.10f * p90Score);
        const float invTemp = 1.0f / softmaxTemp;
        const float uniformWeight = 1.0f / static_cast<float>(nFrames);

        LOGI("[FocusStack] pyrLevels=%d scoreSize=%dx%d p90=%.3f noiseFloor=%.3f flatThr=%.3f temp=%.3f",
             kPyramidLevels, scoreSize.width, scoreSize.height,
             p90Score, noiseFloor, flatContrastThreshold, softmaxTemp);

        // Smooth edge-confidence gate in [0.0f, 1.0f]:
        //   0.0 where maxScore < noiseFloor or (maxScore - minScore) < flatContrastThreshold
        //   -> equal 1/nFrames averaging to suppress sensor noise / mottling on flat walls.
        //   1.0 where clear real focus contrast exists -> soft exp((score - maxScore)/temp) weights.
        cv::Mat contrast = maxScore - minScore;
        minScore.release();

        cv::Mat magGate = (maxScore - noiseFloor) * (1.0f / std::max(noiseFloor, 1e-4f));
        cv::min(cv::max(magGate, 0.0f), 1.0f, magGate);

        cv::Mat diffGate = (contrast - flatContrastThreshold) *
                           (1.0f / std::max(flatContrastThreshold, 1e-4f));
        contrast.release();
        cv::min(cv::max(diffGate, 0.0f), 1.0f, diffGate);

        cv::Mat edgeConfidence = magGate.mul(diffGate);
        magGate.release();
        diffGate.release();

        // 3b. Soft confidence weights at 0.5x resolution
        std::vector<cv::Mat> rawWeightsHalf(nFrames);
        cv::Mat rawSumHalf(scoreSize, CV_32F, cv::Scalar(0.0f));
        for (size_t i = 0; i < nFrames; ++i) {
            cv::Mat shifted = (scoreMaps[i] - maxScore) * invTemp;
            scoreMaps[i].release();
            cv::max(shifted, -30.0f, shifted);  // avoid underflow/denormals
            cv::Mat conf;
            cv::exp(shifted, conf);
            shifted.release();
            rawSumHalf += conf;
            rawWeightsHalf[i] = std::move(conf);
        }
        scoreMaps.clear();
        maxScore.release();

        cv::Mat invRawSumHalf;
        cv::divide(1.0f, rawSumHalf + 1e-6f, invRawSumHalf);
        rawSumHalf.release();

        // Optional AI de-ghost mask loaded once at full resolution (1.0 = moving foreground)
        cv::Mat movingMaskF;
        if (!deghostMaskPath.empty()) {
            cv::Mat maskGray = cv::imread(deghostMaskPath, cv::IMREAD_GRAYSCALE);
            if (!maskGray.empty()) {
                cv::Mat maskResized;
                cv::resize(maskGray, maskResized, refSize, 0, 0, cv::INTER_LINEAR);
                maskGray.release();
                maskResized.convertTo(movingMaskF, CV_32F, 1.0 / 255.0);
                maskResized.release();
                LOGI("[FocusStack] Loaded AI de-ghost mask (%s) -> bestRef=%zu",
                     deghostMaskPath.c_str(), bestRefIdx);
            }
        }

        // Blend flat-region uniform prior with soft edge confidence, smooth at 0.5x (21x21, sigma=5.0),
        // upsample to refSize, apply optional de-ghost override, and accumulate base weightSum.
        std::vector<cv::Mat> baseMasks(nFrames);
        cv::Mat weightSum(refSize, CV_32F, cv::Scalar(0.0f));
        cv::Mat flatWeight = (1.0f - edgeConfidence) * uniformWeight;

        for (size_t i = 0; i < nFrames; ++i) {
            cv::Mat edgeWeight = rawWeightsHalf[i].mul(invRawSumHalf);
            rawWeightsHalf[i].release();

            cv::Mat halfMask = flatWeight + edgeConfidence.mul(edgeWeight);
            edgeWeight.release();

            cv::GaussianBlur(halfMask, halfMask, cv::Size(21, 21), 5.0);

            cv::Mat fullMask;
            cv::resize(halfMask, fullMask, refSize, 0, 0, cv::INTER_LINEAR);
            halfMask.release();

            if (!movingMaskF.empty()) {
                const float refVal = (i == bestRefIdx) ? 1.0f : 0.0f;
                fullMask = fullMask.mul(1.0f - movingMaskF) + movingMaskF * refVal;
            }

            weightSum += fullMask;
            baseMasks[i] = std::move(fullMask);
        }
        rawWeightsHalf.clear();
        invRawSumHalf.release();
        edgeConfidence.release();
        flatWeight.release();
        movingMaskF.release();

        cv::Mat denomBase = weightSum + 1e-6f;
        weightSum.release();

        // 3c. Build Gaussian mask pyramids for every frame and accumulate per-level weight sums
        std::vector<std::vector<cv::Mat>> maskPyrs(nFrames);
        std::vector<cv::Mat> levelWeightSum(static_cast<size_t>(kPyramidLevels));

        for (size_t i = 0; i < nFrames; ++i) {
            cv::Mat normMask;
            cv::divide(baseMasks[i], denomBase, normMask);
            baseMasks[i].release();

            maskPyrs[i] = buildGaussianPyramid(normMask, kPyramidLevels);
            normMask.release();

            for (int lvl = 0; lvl < kPyramidLevels; ++lvl) {
                if (levelWeightSum[lvl].empty()) {
                    levelWeightSum[lvl] = maskPyrs[i][lvl].clone();
                } else {
                    levelWeightSum[lvl] += maskPyrs[i][lvl];
                }
            }
        }
        baseMasks.clear();
        denomBase.release();

        // 4. Normalize all frames to [0.0f, 1.0f], build safe Laplacian pyramids,
        //    re-normalize maskPyr[lvl] /= (sumAtLevel + 1e-6f) at every level, and blend.
        std::vector<cv::Mat> blendedPyr(static_cast<size_t>(kPyramidLevels));
        for (size_t i = 0; i < nFrames; ++i) {
            cv::Mat frameF;
            frames[i].convertTo(frameF, CV_32FC3, 1.0 / 255.0);
            frames[i].release();

            std::vector<cv::Mat> lapPyr = buildLaplacianPyramidSafe(frameF, kPyramidLevels);
            frameF.release();

            for (int lvl = 0; lvl < kPyramidLevels; ++lvl) {
                cv::Mat normMaskLvl;
                cv::divide(maskPyrs[i][lvl], levelWeightSum[lvl] + 1e-6f, normMaskLvl);
                maskPyrs[i][lvl].release();

                cv::Mat weighted = multiplyMask3C(lapPyr[lvl], normMaskLvl);
                lapPyr[lvl].release();
                normMaskLvl.release();

                if (blendedPyr[lvl].empty()) {
                    blendedPyr[lvl] = std::move(weighted);
                } else {
                    blendedPyr[lvl] += weighted;
                }
            }
            maskPyrs[i].clear();
        }
        maskPyrs.clear();
        levelWeightSum.clear();
        frames.clear();

        // Safe reconstruction from coarsest level up with explicit prev/target Size
        cv::Mat result = reconstructLaplacianPyramidSafe(blendedPyr);
        blendedPyr.clear();

        // Strictly clamp to [0.0f, 1.0f] and convert back to 8-bit BGR
        result = cv::min(cv::max(result, 0.0f), 1.0f);
        cv::Mat outputU8;
        result.convertTo(outputU8, CV_8UC3, 255.0);
        result.release();
        LOGI("[FocusStack] merge (adaptive [0,1] %d-level Laplacian pyramid): %lld ms",
             kPyramidLevels, elapsedMs(tMerge));

        const auto tSave = Clock::now();
        const bool saved = saveJpeg96(outPath, outputU8);
        LOGI("[FocusStack] save=%d in %lld ms | total=%lld ms",
             saved ? 1 : 0, elapsedMs(tSave), elapsedMs(tTotal));
        return saved ? JNI_TRUE : JNI_FALSE;
    } catch (const cv::Exception& e) {
        LOGE("OpenCV exception in alignAndFocusStack: %s", e.what());
        return JNI_FALSE;
    } catch (const std::exception& e) {
        LOGE("Std exception in alignAndFocusStack: %s", e.what());
        return JNI_FALSE;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_arnab_stackcam_NativeStacker_alignAndExposureStack(
    JNIEnv* env,
    jobject /* thiz */,
    jobjectArray imagePaths,
    jstring outputPath,
    jint mode,
    jstring darkFramePath,
    jfloatArray imuHomographiesArray,
    jfloatArray shakeScoresArray,
    jfloatArray frameWeightsArray,
    jstring deghostMaskPathJni
) {
    const auto tTotal = Clock::now();
    try {
        const std::vector<std::string> paths = jstringArrayToVector(env, imagePaths);
        const std::string outPath = jstringToStdString(env, outputPath);
        const std::string darkPath = jstringToStdString(env, darkFramePath);
        const std::vector<float> imuH = jfloatArrayToVector(env, imuHomographiesArray);
        const std::vector<float> shakeScores = jfloatArrayToVector(env, shakeScoresArray);
        const std::vector<float> frameWeights = jfloatArrayToVector(env, frameWeightsArray);
        const std::string deghostMaskPath = jstringToStdString(env, deghostMaskPathJni);

        if (paths.empty() || outPath.empty()) return JNI_FALSE;
        if (paths.size() == 1) return copyFileBinary(paths[0], outPath) ? JNI_TRUE : JNI_FALSE;

        const auto tLoad = Clock::now();
        cv::Size refSize;
        std::vector<cv::Mat> frames = loadFrames(paths, refSize);
        LOGI("[ExposureStack] load: %zu frames (%dx%d) mode=%d in %lld ms",
             frames.size(), refSize.width, refSize.height, static_cast<int>(mode), elapsedMs(tLoad));

        if (frames.empty()) return JNI_FALSE;
        if (frames.size() == 1) return saveJpeg96(outPath, frames[0]) ? JNI_TRUE : JNI_FALSE;

        // Optional dark-frame subtraction
        if (!darkPath.empty()) {
            cv::Mat darkFrame = cv::imread(darkPath, cv::IMREAD_COLOR);
            if (!darkFrame.empty() && darkFrame.size() == refSize && darkFrame.type() == frames[0].type()) {
                for (auto& frame : frames) {
                    cv::subtract(frame, darkFrame, frame);
                }
                LOGI("[ExposureStack] dark-frame subtraction applied");
            }
            darkFrame.release();
        }

        const size_t refIdx = frames.size() / 2;
        const bool hasImu = (imuH.size() == frames.size() * 9);
        const bool hasShake = (shakeScores.size() == frames.size());
        const bool hasFrameWeights = (frameWeights.size() == frames.size());

        size_t bestRefIdx = refIdx;
        if (hasFrameWeights) {
            float bestW = -1.0f;
            for (size_t i = 0; i < frames.size(); ++i) {
                if (frameWeights[i] > bestW) {
                    bestW = frameWeights[i];
                    bestRefIdx = i;
                }
            }
        }

        // 2. Bounded IMU pre-warp + MTB translation refinement
        const auto tAlign = Clock::now();
        constexpr int kMaxImuCheckWidth = 640;
        const double imuScale = (refSize.width > kMaxImuCheckWidth)
            ? static_cast<double>(kMaxImuCheckWidth) / static_cast<double>(refSize.width)
            : 1.0;

        cv::Mat refGray;
        cv::cvtColor(frames[refIdx], refGray, cv::COLOR_BGR2GRAY);
        cv::Mat refGrayImu;
        cv::resize(refGray, refGrayImu, cv::Size(), imuScale, imuScale, cv::INTER_AREA);

        const int maxMtbShift = static_cast<int>(0.05 * std::min(refSize.width, refSize.height));
        cv::Ptr<cv::AlignMTB> alignMtb = cv::createAlignMTB(5, 4, false);
        for (size_t i = 0; i < frames.size(); ++i) {
            if (i == refIdx) continue;
            if (hasImu) {
                frames[i] = applyImuHomographyWithGuard(refGrayImu, imuScale, frames[i], &imuH[i * 9]);
            }
            cv::Mat frameGray;
            cv::cvtColor(frames[i], frameGray, cv::COLOR_BGR2GRAY);
            cv::Point shift = alignMtb->calculateShift(refGray, frameGray);
            frameGray.release();

            if (std::abs(shift.x) <= maxMtbShift && std::abs(shift.y) <= maxMtbShift) {
                if (shift.x != 0 || shift.y != 0) {
                    cv::Mat shifted;
                    alignMtb->shiftMat(frames[i], shifted, shift);
                    frames[i] = std::move(shifted);
                }
                LOGI("[ExposureStack] MTB shift frame[%zu]: (%d, %d)", i, shift.x, shift.y);
            } else {
                LOGI("[ExposureStack] Rejected wild MTB shift frame[%zu]: (%d, %d)", i, shift.x, shift.y);
            }
        }
        refGrayImu.release();
        refGray.release();
        LOGI("[ExposureStack] align: %lld ms", elapsedMs(tAlign));

        cv::Mat deghostMaskF;
        cv::Mat bestRefCopy;
        if (!deghostMaskPath.empty()) {
            cv::Mat maskGray = cv::imread(deghostMaskPath, cv::IMREAD_GRAYSCALE);
            if (!maskGray.empty()) {
                cv::Mat maskResized;
                cv::resize(maskGray, maskResized, refSize, 0, 0, cv::INTER_LINEAR);
                maskResized.convertTo(deghostMaskF, CV_32F, 1.0 / 255.0);
                bestRefCopy = frames[bestRefIdx].clone();
            }
        }

        const auto tMerge = Clock::now();
        cv::Mat outputU8;

        if (mode == 0) {
            // NATURAL Mertens HDR fusion: prioritize well-exposed midtones (1.0f),
            // gentle saturation (0.5f), and low contrast bias (0.2f) — ZERO deep-fried halos!
            cv::Mat fusedFloat;
            cv::Ptr<cv::MergeMertens> mergeMertens = cv::createMergeMertens(0.2f, 0.5f, 1.0f);
            mergeMertens->process(frames, fusedFloat);
            frames.clear();

            if (!deghostMaskF.empty() && !bestRefCopy.empty()) {
                cv::Mat refF;
                bestRefCopy.convertTo(refF, CV_32FC3, 1.0 / 255.0);
                fusedFloat = multiplyMask3C(fusedFloat, 1.0f - deghostMaskF) +
                             multiplyMask3C(refF, deghostMaskF);
                refF.release();
            }

            cv::min(fusedFloat, 1.0f, fusedFloat);
            cv::max(fusedFloat, 0.0f, fusedFloat);
            fusedFloat.convertTo(outputU8, CV_8UC3, 255.0);
            fusedFloat.release();
            LOGI("[ExposureStack] merge (natural Mertens HDR): %lld ms", elapsedMs(tMerge));
        } else {
            // Mode 1: Motion-aware robust averaging
            cv::Mat refF;
            frames[bestRefIdx].convertTo(refF, CV_32FC3);
            cv::Mat accum(refSize, CV_32FC3, cv::Scalar(0.0f, 0.0f, 0.0f));
            cv::Mat weightSum(refSize, CV_32F, cv::Scalar(0.0f));

            for (size_t i = 0; i < frames.size(); ++i) {
                const float motionW = hasShake ? computeMotionQualityWeight(shakeScores[i]) : 1.0f;
                const float sensorW = hasFrameWeights ? std::max(0.2f, frameWeights[i]) : 1.0f;
                const float framePrior = motionW * sensorW;
                cv::Mat frameF;
                frames[i].convertTo(frameF, CV_32FC3);
                frames[i].release();

                if (i == bestRefIdx) {
                    accum += frameF * framePrior;
                    weightSum += framePrior;
                } else {
                    cv::Mat diff, diffGray;
                    cv::absdiff(frameF, refF, diff);
                    cv::cvtColor(diff, diffGray, cv::COLOR_BGR2GRAY);
                    diff.release();

                    cv::Mat pixelW;
                    cv::Mat scaled = diffGray * (1.0 / 18.0);
                    diffGray.release();
                    cv::multiply(scaled, scaled, scaled);
                    cv::exp(-scaled, pixelW);
                    scaled.release();
                    pixelW *= framePrior;
                    if (!deghostMaskF.empty()) {
                        pixelW = pixelW.mul(1.0f - deghostMaskF);
                    }

                    accum += multiplyMask3C(frameF, pixelW);
                    weightSum += pixelW;
                    pixelW.release();
                }
                frameF.release();
            }
            refF.release();
            frames.clear();

            cv::max(weightSum, 1e-6f, weightSum);
            cv::Mat w3;
            cv::Mat ch[3] = {weightSum, weightSum, weightSum};
            cv::merge(ch, 3, w3);
            cv::divide(accum, w3, accum);
            w3.release();
            weightSum.release();

            cv::min(accum, 255.0f, accum);
            cv::max(accum, 0.0f, accum);
            accum.convertTo(outputU8, CV_8UC3);
            accum.release();
            LOGI("[ExposureStack] merge (robust NR): %lld ms", elapsedMs(tMerge));
        }
        deghostMaskF.release();
        bestRefCopy.release();

        const auto tSave = Clock::now();
        const bool saved = saveJpeg96(outPath, outputU8);
        LOGI("[ExposureStack] save=%d in %lld ms | total=%lld ms",
             saved ? 1 : 0, elapsedMs(tSave), elapsedMs(tTotal));
        return saved ? JNI_TRUE : JNI_FALSE;
    } catch (const cv::Exception& e) {
        LOGE("OpenCV exception in alignAndExposureStack: %s", e.what());
        return JNI_FALSE;
    } catch (const std::exception& e) {
        LOGE("Std exception in alignAndExposureStack: %s", e.what());
        return JNI_FALSE;
    }
}

}  // extern "C"
