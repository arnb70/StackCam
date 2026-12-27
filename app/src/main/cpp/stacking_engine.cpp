#include <jni.h>
#include <android/log.h>
#include <opencv2/opencv.hpp>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>

#define LOG_TAG "StackCamNative"
#define PERF_TAG "StackCamPerf"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define PERFI(...) __android_log_print(ANDROID_LOG_INFO, PERF_TAG, __VA_ARGS__)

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

void writeTimingsOut(JNIEnv* env, jlongArray timingsOut, long long loadMs, long long alignMs, long long mergeMs, long long saveMs) {
    if (timingsOut == nullptr) return;
    const jsize len = env->GetArrayLength(timingsOut);
    if (len < 4) return;
    const jlong vals[4] = {
        static_cast<jlong>(loadMs),
        static_cast<jlong>(alignMs),
        static_cast<jlong>(mergeMs),
        static_cast<jlong>(saveMs)
    };
    env->SetLongArrayRegion(timingsOut, 0, 4, vals);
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

struct AlignTransformResult {
    cv::Mat matrix3x3;  // CV_64F 3x3 mapping curr (full-res) -> prev (full-res)
    const char* method = "IDENTITY";
    int inliers = 0;
    double scale = 1.0;
    double angleDeg = 0.0;
    double tx = 0.0;
    double ty = 0.0;
    bool applied = false;
};

cv::Mat affine2x3To3x3(const cv::Mat& a2x3) {
    cv::Mat m = cv::Mat::eye(3, 3, CV_64F);
    a2x3.convertTo(m(cv::Rect(0, 0, 3, 2)), CV_64F);
    return m;
}

bool checkAffineBounds(
    const cv::Mat& m3x3,
    const cv::Size& fullSize,
    double minScale,
    double maxScale,
    double maxAngleDeg,
    double maxShiftRatio,
    double& outScale,
    double& outAngleDeg,
    double& outTx,
    double& outTy
) {
    if (m3x3.empty() || m3x3.rows != 3 || m3x3.cols != 3) return false;
    for (int r = 0; r < 2; ++r) {
        for (int c = 0; c < 3; ++c) {
            if (!std::isfinite(m3x3.at<double>(r, c))) return false;
        }
    }
    const double a00 = m3x3.at<double>(0, 0);
    const double a10 = m3x3.at<double>(1, 0);
    outScale = std::hypot(a00, a10);
    outAngleDeg = std::abs(std::atan2(a10, a00) * 180.0 / CV_PI);
    outTx = m3x3.at<double>(0, 2);
    outTy = m3x3.at<double>(1, 2);
    const double shiftNorm = std::hypot(outTx, outTy);
    const double maxShift = maxShiftRatio * std::min(fullSize.width, fullSize.height);
    return outScale >= minScale && outScale <= maxScale &&
           outAngleDeg <= maxAngleDeg && shiftNorm <= maxShift;
}

/**
 * Computes a pairwise 3x3 affine transform mapping `currGraySmall` -> `prevGraySmall`,
 * scaled to `fullSize` coordinates.
 *
 * Strategy:
 *   1. Try ORB + estimateAffinePartial2D (RANSAC, reproj=3.0).
 *   2. If ORB yields < 16 good matches/inliers or fails bounds, fall back to
 *      cv::findTransformECC (MOTION_AFFINE, maxWidth=512, TermCriteria(COUNT|EPS, 40, 1e-4))
 *      accepted strictly only if it passes the same bounds and lowers central-ROI MAD error.
 */
AlignTransformResult alignPairTransform(
    const cv::Mat& prevGraySmall,
    const cv::Mat& currGraySmall,
    const cv::Size& fullSize,
    double scaleFactor,
    const cv::Ptr<cv::ORB>& orb,
    const cv::Ptr<cv::BFMatcher>& matcher,
    double alignRoiMargin = 0.12,
    double maxScaleDelta = 0.10
) {
    const double kMinPairScale = std::max(0.75, 1.0 - maxScaleDelta);
    const double kMaxPairScale = std::min(1.25, 1.0 + maxScaleDelta);
    constexpr double kMaxAngleDeg = 4.0;
    constexpr double kMaxShiftRatio = 0.06;
    constexpr int kMinOrbMatches = 16;

    AlignTransformResult result;
    result.matrix3x3 = cv::Mat::eye(3, 3, CV_64F);

    // Mask out outer lens-distortion corners during ORB feature extraction (critical for 119° ultrawide).
    cv::Mat orbMask;
    const int orbMx = std::clamp(static_cast<int>(prevGraySmall.cols * alignRoiMargin), 0, prevGraySmall.cols / 3);
    const int orbMy = std::clamp(static_cast<int>(prevGraySmall.rows * alignRoiMargin), 0, prevGraySmall.rows / 3);
    if (orbMx > 0 || orbMy > 0) {
        orbMask = cv::Mat::zeros(prevGraySmall.size(), CV_8U);
        orbMask(cv::Rect(orbMx, orbMy, prevGraySmall.cols - 2 * orbMx, prevGraySmall.rows - 2 * orbMy)).setTo(255);
    }

    // 1. Primary path: ORB + RANSAC partial affine
    std::vector<cv::KeyPoint> prevKp, currKp;
    cv::Mat prevDesc, currDesc;
    orb->detectAndCompute(prevGraySmall, orbMask, prevKp, prevDesc);
    orb->detectAndCompute(currGraySmall, orbMask, currKp, currDesc);
    orbMask.release();

    if (!prevDesc.empty() && !currDesc.empty() &&
        prevKp.size() >= kMinOrbMatches && currKp.size() >= kMinOrbMatches) {
        std::vector<std::vector<cv::DMatch>> knnMatches;
        matcher->knnMatch(currDesc, prevDesc, knnMatches, 2);

        std::vector<cv::Point2f> srcPts, dstPts;
        srcPts.reserve(knnMatches.size());
        dstPts.reserve(knnMatches.size());

        constexpr float kLoweRatio = 0.72f;
        for (const auto& pair : knnMatches) {
            if (pair.size() == 2 && pair[0].distance < kLoweRatio * pair[1].distance) {
                srcPts.push_back(currKp[pair[0].queryIdx].pt);
                dstPts.push_back(prevKp[pair[0].trainIdx].pt);
            }
        }

        if (srcPts.size() >= kMinOrbMatches) {
            cv::Mat inlierMask;
            cv::Mat affineSmall = cv::estimateAffinePartial2D(
                srcPts, dstPts, inlierMask, cv::RANSAC, 3.0
            );
            const int inliers = inlierMask.empty() ? 0 : cv::countNonZero(inlierMask);
            if (!affineSmall.empty() && inliers >= kMinOrbMatches) {
                cv::Mat mFull = affine2x3To3x3(affineSmall);
                if (scaleFactor < 0.999) {
                    mFull.at<double>(0, 2) /= scaleFactor;
                    mFull.at<double>(1, 2) /= scaleFactor;
                }
                double s = 1.0, ang = 0.0, tx = 0.0, ty = 0.0;
                if (checkAffineBounds(mFull, fullSize, kMinPairScale, kMaxPairScale,
                                      kMaxAngleDeg, kMaxShiftRatio, s, ang, tx, ty)) {
                    result.matrix3x3 = mFull;
                    result.method = "ORB";
                    result.inliers = inliers;
                    result.scale = s;
                    result.angleDeg = ang;
                    result.tx = tx;
                    result.ty = ty;
                    result.applied = true;
                    prevDesc.release();
                    currDesc.release();
                    return result;
                }
            }
        }
    }
    prevDesc.release();
    currDesc.release();
    prevKp.clear();
    currKp.clear();

    // 2. Fallback path: ECC (MOTION_AFFINE) on further downsampled grayscale (maxWidth = 512 px)
    constexpr int kEccMaxWidth = 512;
    const double eccRelScale = (prevGraySmall.cols > kEccMaxWidth)
        ? static_cast<double>(kEccMaxWidth) / static_cast<double>(prevGraySmall.cols)
        : 1.0;

    cv::Mat prevEccU8, currEccU8, prevEccF, currEccF;
    if (eccRelScale < 0.999) {
        cv::resize(prevGraySmall, prevEccU8, cv::Size(), eccRelScale, eccRelScale, cv::INTER_AREA);
        cv::resize(currGraySmall, currEccU8, prevEccU8.size(), 0, 0, cv::INTER_AREA);
    } else {
        prevEccU8 = prevGraySmall;
        currEccU8 = currGraySmall;
    }
    prevEccU8.convertTo(prevEccF, CV_32F, 1.0 / 255.0);
    currEccU8.convertTo(currEccF, CV_32F, 1.0 / 255.0);

    try {
        cv::Mat warpPrevToCurr = cv::Mat::eye(2, 3, CV_32F);
        cv::TermCriteria criteria(
            cv::TermCriteria::COUNT | cv::TermCriteria::EPS,
            40,
            1e-4
        );
        cv::findTransformECC(prevEccF, currEccF, warpPrevToCurr, cv::MOTION_AFFINE, criteria);

        // Check central-ROI MAD improvement relative to identity
        cv::Mat warpedCurrF;
        cv::warpAffine(
            currEccF, warpedCurrF, warpPrevToCurr, prevEccF.size(),
            cv::INTER_LINEAR | cv::WARP_INVERSE_MAP, cv::BORDER_REPLICATE
        );

        const int mx = std::clamp(static_cast<int>(prevEccF.cols * alignRoiMargin), 0, prevEccF.cols / 3);
        const int my = std::clamp(static_cast<int>(prevEccF.rows * alignRoiMargin), 0, prevEccF.rows / 3);
        const cv::Rect roi(mx, my, prevEccF.cols - 2 * mx, prevEccF.rows - 2 * my);

        cv::Mat diffId, diffEcc;
        cv::absdiff(prevEccF(roi), currEccF(roi), diffId);
        cv::absdiff(prevEccF(roi), warpedCurrF(roi), diffEcc);
        const double errId = cv::mean(diffId)[0];
        const double errEcc = cv::mean(diffEcc)[0];
        warpedCurrF.release();

        if (errEcc < errId * 0.99) {
            // Invert prev->curr matrix to get curr->prev mapping
            cv::Mat mPrevToCurr3 = affine2x3To3x3(warpPrevToCurr);
            cv::Mat mEccCurrToPrev3;
            cv::invert(mPrevToCurr3, mEccCurrToPrev3);

            const double fullFromEccScale = scaleFactor * eccRelScale;
            if (fullFromEccScale > 1e-6 && fullFromEccScale < 0.999) {
                mEccCurrToPrev3.at<double>(0, 2) /= fullFromEccScale;
                mEccCurrToPrev3.at<double>(1, 2) /= fullFromEccScale;
            }

            double s = 1.0, ang = 0.0, tx = 0.0, ty = 0.0;
            if (checkAffineBounds(mEccCurrToPrev3, fullSize, kMinPairScale, kMaxPairScale,
                                  kMaxAngleDeg, kMaxShiftRatio, s, ang, tx, ty)) {
                result.matrix3x3 = mEccCurrToPrev3;
                result.method = "ECC";
                result.scale = s;
                result.angleDeg = ang;
                result.tx = tx;
                result.ty = ty;
                result.applied = true;
            } else {
                LOGI("[Align][ECC] Out of bounds: scale=%.3f angle=%.2fdeg shift=(%.1f,%.1f)",
                     s, ang, tx, ty);
            }
        } else {
            LOGI("[Align][ECC] Rejected (no MAD gain): %.4f -> %.4f", errId, errEcc);
        }
    } catch (const cv::Exception& e) {
        LOGI("[Align][ECC] Did not converge: %s", e.what());
    }

    prevEccF.release();
    currEccF.release();
    return result;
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
    jstring deghostMaskPathJni,
    jstring sessionPlanesDirJni,
    jstring focusMapOutputPathJni,
    jint workerThreadsJni,
    jboolean highMemModeJni,
    jlongArray timingsOutJni,
    jfloat noiseFloorScaleJni,
    jfloat alignRoiMarginJni,
    jfloat maxScaleDeltaJni,
    jint targetOutputWidthJni,
    jint targetOutputHeightJni
) {
    const auto tTotal = Clock::now();
    try {
        const int workerThreads = std::clamp(static_cast<int>(workerThreadsJni), 2, 6);
        const bool highMemMode = (highMemModeJni == JNI_TRUE);
        const float noiseFloorScale = std::clamp(static_cast<float>(noiseFloorScaleJni), 0.4f, 3.0f);
        const double alignRoiMargin = std::clamp(static_cast<double>(alignRoiMarginJni), 0.05, 0.30);
        const double maxScaleDelta = std::clamp(static_cast<double>(maxScaleDeltaJni), 0.04, 0.20);
        const int targetOutW = static_cast<int>(targetOutputWidthJni);
        const int targetOutH = static_cast<int>(targetOutputHeightJni);
        cv::setNumThreads(workerThreads);

        const std::vector<std::string> paths = jstringArrayToVector(env, imagePaths);
        const std::string outPath = jstringToStdString(env, outputPath);
        const std::vector<float> imuH = jfloatArrayToVector(env, imuHomographiesArray);
        const std::vector<float> shakeScores = jfloatArrayToVector(env, shakeScoresArray);
        const std::vector<float> frameWeights = jfloatArrayToVector(env, frameWeightsArray);
        const std::string deghostMaskPath = jstringToStdString(env, deghostMaskPathJni);
        const std::string sessionPlanesDir = jstringToStdString(env, sessionPlanesDirJni);
        const std::string focusMapOutputPath = jstringToStdString(env, focusMapOutputPathJni);

        LOGI("[FocusStack] start: paths=%zu threads=%d highMem=%d noiseScale=%.2f roiMargin=%.2f scaleDelta=%.2f",
             paths.size(), workerThreads, highMemMode ? 1 : 0,
             noiseFloorScale, alignRoiMargin, maxScaleDelta);

        if (paths.empty() || outPath.empty()) return JNI_FALSE;
        if (paths.size() == 1) return copyFileBinary(paths[0], outPath) ? JNI_TRUE : JNI_FALSE;

        // 1. Load images
        const auto tLoad = Clock::now();
        cv::Size refSize;
        std::vector<cv::Mat> frames = loadFrames(paths, refSize);
        const long long loadMs = elapsedMs(tLoad);
        LOGI("[FocusStack] load: %zu frames (%dx%d) in %lld ms",
             frames.size(), refSize.width, refSize.height, loadMs);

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

        // 2. Bounded IMU pre-warp + sequential (pairwise) focus-breathing alignment outward from refIdx
        //    with ORB -> ECC fallback and SINGLE final cv::warpAffine per frame (no double-resampling).
        const auto tAlign = Clock::now();
        const size_t nFrames = frames.size();

        constexpr int kMaxImuCheckWidth = 640;
        const double imuScale = (refSize.width > kMaxImuCheckWidth)
            ? static_cast<double>(kMaxImuCheckWidth) / static_cast<double>(refSize.width)
            : 1.0;

        constexpr int kMaxAlignWidth = 1280;
        const double scaleFactor = (refSize.width > kMaxAlignWidth)
            ? static_cast<double>(kMaxAlignWidth) / static_cast<double>(refSize.width)
            : 1.0;

        if (hasImu) {
            cv::Mat refGray, refGrayImu;
            cv::cvtColor(frames[refIdx], refGray, cv::COLOR_BGR2GRAY);
            cv::resize(refGray, refGrayImu, cv::Size(), imuScale, imuScale, cv::INTER_AREA);
            refGray.release();
            for (size_t i = 0; i < nFrames; ++i) {
                if (i == refIdx) continue;
                frames[i] = applyImuHomographyWithGuard(refGrayImu, imuScale, frames[i], &imuH[i * 9]);
            }
            refGrayImu.release();
        }

        // Helper lambda to grab downscaled grayscale frame on demand (low RAM)
        auto makeGraySmall = [&](const cv::Mat& bgr) -> cv::Mat {
            cv::Mat gray, small;
            cv::cvtColor(bgr, gray, cv::COLOR_BGR2GRAY);
            if (scaleFactor < 0.999) {
                cv::resize(gray, small, cv::Size(), scaleFactor, scaleFactor, cv::INTER_AREA);
                gray.release();
                return small;
            }
            return gray;
        };

        cv::Ptr<cv::ORB> orb = cv::ORB::create(1500);
        cv::Ptr<cv::BFMatcher> matcher = cv::BFMatcher::create(cv::NORM_HAMMING, false);
        std::vector<cv::Mat> cumulativeAffine(nFrames);
        cumulativeAffine[refIdx] = cv::Mat::eye(3, 3, CV_64F);

        // Forward chain: i = refIdx + 1 .. nFrames - 1 (align frame[i] -> frame[i - 1])
        cv::Mat prevGraySmall = makeGraySmall(frames[refIdx]);
        for (size_t i = refIdx + 1; i < nFrames; ++i) {
            cv::Mat currGraySmall = makeGraySmall(frames[i]);
            AlignTransformResult pair = alignPairTransform(
                prevGraySmall, currGraySmall, refSize, scaleFactor, orb, matcher,
                alignRoiMargin, maxScaleDelta
            );
            cumulativeAffine[i] = cumulativeAffine[i - 1] * pair.matrix3x3;
            LOGI("[FocusAlign][FWD] frame[%zu]->[%zu] method=%s inliers=%d scale=%.4f angle=%.2fdeg shift=(%.1f,%.1f)",
                 i, i - 1, pair.method, pair.inliers, pair.scale, pair.angleDeg, pair.tx, pair.ty);
            prevGraySmall.release();
            prevGraySmall = std::move(currGraySmall);
        }
        prevGraySmall.release();

        // Backward chain: i = refIdx - 1 .. 0 (align frame[i] -> frame[i + 1])
        if (refIdx > 0) {
            cv::Mat nextGraySmall = makeGraySmall(frames[refIdx]);
            for (size_t step = refIdx; step-- > 0;) {
                cv::Mat currGraySmall = makeGraySmall(frames[step]);
                AlignTransformResult pair = alignPairTransform(
                    nextGraySmall, currGraySmall, refSize, scaleFactor, orb, matcher,
                    alignRoiMargin, maxScaleDelta
                );
                cumulativeAffine[step] = cumulativeAffine[step + 1] * pair.matrix3x3;
                LOGI("[FocusAlign][BWD] frame[%zu]->[%zu] method=%s inliers=%d scale=%.4f angle=%.2fdeg shift=(%.1f,%.1f)",
                     step, step + 1, pair.method, pair.inliers, pair.scale, pair.angleDeg, pair.tx, pair.ty);
                nextGraySmall.release();
                nextGraySmall = std::move(currGraySmall);
            }
            nextGraySmall.release();
        }

        // Single final cv::warpAffine per frame + track valid-overlap intersection bounding box
        int invalidMarginX = 0;
        int invalidMarginY = 0;
        int cropLeft = 0;
        int cropTop = 0;
        int cropRight = refSize.width;
        int cropBottom = refSize.height;
        bool anyFrameWarped = false;

        for (size_t i = 0; i < nFrames; ++i) {
            if (i == refIdx) continue;
            double cumScale = 1.0, cumAngle = 0.0, cumTx = 0.0, cumTy = 0.0;
            const double cumScaleMargin = std::min(0.25, maxScaleDelta * 1.4);
            const bool cumValid = checkAffineBounds(
                cumulativeAffine[i], refSize, 1.0 - cumScaleMargin, 1.0 + cumScaleMargin, 8.0, 0.12,
                cumScale, cumAngle, cumTx, cumTy
            );
            if (!cumValid) {
                LOGI("[FocusAlign] Cumulative frame[%zu] out of bounds (scale=%.3f angle=%.2fdeg shift=%.1f,%.1f) -> skipped",
                     i, cumScale, cumAngle, cumTx, cumTy);
                cumulativeAffine[i].release();
                continue;
            }

            // Compute inward invalid border margin where outward BORDER_REPLICATE may occur
            const cv::Mat& m = cumulativeAffine[i];
            const double w = static_cast<double>(refSize.width - 1);
            const double h = static_cast<double>(refSize.height - 1);
            auto mapPt = [&](double x, double y) -> cv::Point2d {
                return cv::Point2d(
                    m.at<double>(0, 0) * x + m.at<double>(0, 1) * y + m.at<double>(0, 2),
                    m.at<double>(1, 0) * x + m.at<double>(1, 1) * y + m.at<double>(1, 2)
                );
            };
            const cv::Point2d tl = mapPt(0.0, 0.0);
            const cv::Point2d tr = mapPt(w, 0.0);
            const cv::Point2d bl = mapPt(0.0, h);
            const cv::Point2d br = mapPt(w, h);
            const double leftIn = std::max({0.0, tl.x, bl.x});
            const double rightIn = std::max({0.0, w - tr.x, w - br.x});
            const double topIn = std::max({0.0, tl.y, tr.y});
            const double botIn = std::max({0.0, h - bl.y, h - br.y});
            invalidMarginX = std::max(invalidMarginX, static_cast<int>(std::ceil(std::max(leftIn, rightIn))));
            invalidMarginY = std::max(invalidMarginY, static_cast<int>(std::ceil(std::max(topIn, botIn))));

            cropLeft = std::max(cropLeft, static_cast<int>(std::ceil(leftIn)));
            cropTop = std::max(cropTop, static_cast<int>(std::ceil(topIn)));
            cropRight = std::min(cropRight, refSize.width - static_cast<int>(std::ceil(rightIn)));
            cropBottom = std::min(cropBottom, refSize.height - static_cast<int>(std::ceil(botIn)));
            anyFrameWarped = true;

            cv::Mat m2x3;
            m(cv::Rect(0, 0, 3, 2)).convertTo(m2x3, CV_64F);
            cv::Mat warped;
            const int borderMode = (cumScale >= 1.0) ? cv::BORDER_REPLICATE : cv::BORDER_REFLECT_101;
            cv::warpAffine(frames[i], warped, m2x3, refSize, cv::INTER_LINEAR, borderMode);
            frames[i] = std::move(warped);
            m2x3.release();
            cumulativeAffine[i].release();
        }
        cumulativeAffine.clear();
        invalidMarginX = std::min(invalidMarginX, refSize.width / 8);
        invalidMarginY = std::min(invalidMarginY, refSize.height / 8);

        // Compute safe valid-overlap auto-crop rectangle (reject if < 75% of original area)
        cv::Rect validCropRect(0, 0, refSize.width, refSize.height);
        bool useAutoCrop = false;
        if (anyFrameWarped) {
            constexpr int kCropPadPx = 4;
            if (cropLeft > 0) cropLeft += kCropPadPx;
            if (cropTop > 0) cropTop += kCropPadPx;
            if (cropRight < refSize.width) cropRight -= kCropPadPx;
            if (cropBottom < refSize.height) cropBottom -= kCropPadPx;

            cropLeft = std::clamp(cropLeft, 0, refSize.width - 1);
            cropTop = std::clamp(cropTop, 0, refSize.height - 1);
            cropRight = std::clamp(cropRight, cropLeft + 1, refSize.width);
            cropBottom = std::clamp(cropBottom, cropTop + 1, refSize.height);

            const int cw = cropRight - cropLeft;
            const int ch = cropBottom - cropTop;
            const double areaRatio = (static_cast<double>(cw) * static_cast<double>(ch)) /
                                     (static_cast<double>(refSize.width) * static_cast<double>(refSize.height));
            if (areaRatio >= 0.75 && (cw < refSize.width || ch < refSize.height)) {
                validCropRect = cv::Rect(cropLeft, cropTop, cw, ch);
                useAutoCrop = true;
                LOGI("[FocusStack] auto-crop enabled: [%d,%d %dx%d] (%.1f%% valid overlap)",
                     cropLeft, cropTop, cw, ch, areaRatio * 100.0);
            } else if (areaRatio < 0.75) {
                LOGI("[FocusStack] auto-crop rejected (%.1f%% < 75%%) -> fallback to full frame",
                     areaRatio * 100.0);
            }
        }

        const long long alignMs = elapsedMs(tAlign);
        LOGI("[FocusStack] align (sequential ORB+ECC ref=%zu, borderMargin=%d,%d, crop=%d): %lld ms",
             refIdx, invalidMarginX, invalidMarginY, useAutoCrop ? 1 : 0, alignMs);

        // Optional high-quality INTER_AREA downsample (e.g. 50MP->24MP 5632x4224, 64MP->32MP 6528x4896)
        // right before Laplacian pyramid blending while RAW DNGs remain strictly untouched.
        if (targetOutW > 0 && targetOutH > 0 &&
            (targetOutW < refSize.width || targetOutH < refSize.height)) {
            const double sx = static_cast<double>(targetOutW) / static_cast<double>(refSize.width);
            const double sy = static_cast<double>(targetOutH) / static_cast<double>(refSize.height);
            const cv::Size dstSize(targetOutW, targetOutH);
            for (size_t i = 0; i < nFrames; ++i) {
                cv::Mat down;
                cv::resize(frames[i], down, dstSize, 0, 0, cv::INTER_AREA);
                frames[i] = std::move(down);
            }
            if (useAutoCrop) {
                const int cx = std::clamp(static_cast<int>(validCropRect.x * sx), 0, targetOutW - 1);
                const int cy = std::clamp(static_cast<int>(validCropRect.y * sy), 0, targetOutH - 1);
                const int cw = std::clamp(static_cast<int>(validCropRect.width * sx), 1, targetOutW - cx);
                const int ch = std::clamp(static_cast<int>(validCropRect.height * sy), 1, targetOutH - cy);
                validCropRect = cv::Rect(cx, cy, cw, ch);
            } else {
                validCropRect = cv::Rect(0, 0, targetOutW, targetOutH);
            }
            invalidMarginX = static_cast<int>(invalidMarginX * sx);
            invalidMarginY = static_cast<int>(invalidMarginY * sy);
            LOGI("[FocusStack] INTER_AREA downsample %dx%d -> %dx%d",
                 refSize.width, refSize.height, targetOutW, targetOutH);
            refSize = dstSize;
        }

        // Standard low-RAM mode: dump aligned planes (JPEG q95) sequentially right after alignment
        // so frames can be freed aggressively during Laplacian pyramid folding.
        // High-mem mode keeps frames resident in RAM and writes planes in parallel after merged.jpg.
        // Standard low-RAM mode: apply photometric gain matching [0.90, 1.10] before saving planes
        // AND before pyramid blending so both merged.jpg and refocusable planes match identically.
        const int pMxEarly = std::clamp(static_cast<int>(refSize.width * alignRoiMargin), 0, refSize.width / 3);
        const int pMyEarly = std::clamp(static_cast<int>(refSize.height * alignRoiMargin), 0, refSize.height / 3);
        const cv::Rect photoRoiEarly(pMxEarly, pMyEarly, refSize.width - 2 * pMxEarly, refSize.height - 2 * pMyEarly);
        const cv::Scalar refMeanEarly = cv::mean(frames[bestRefIdx](photoRoiEarly));
        for (size_t i = 0; i < nFrames; ++i) {
            if (i == bestRefIdx) continue;
            const cv::Scalar fMean = cv::mean(frames[i](photoRoiEarly));
            const double gb = (fMean[0] > 1.0) ? std::clamp(refMeanEarly[0] / fMean[0], 0.90, 1.10) : 1.0;
            const double gg = (fMean[1] > 1.0) ? std::clamp(refMeanEarly[1] / fMean[1], 0.90, 1.10) : 1.0;
            const double gr = (fMean[2] > 1.0) ? std::clamp(refMeanEarly[2] / fMean[2], 0.90, 1.10) : 1.0;
            if (std::abs(gb - 1.0) > 0.005 || std::abs(gg - 1.0) > 0.005 || std::abs(gr - 1.0) > 0.005) {
                cv::multiply(frames[i], cv::Scalar(gb, gg, gr), frames[i]);
            }
        }

        long long seqDumpMs = 0;
        if (!highMemMode && !sessionPlanesDir.empty()) {
            const auto tDump = Clock::now();
            std::vector<int> planeParams = {cv::IMWRITE_JPEG_QUALITY, 95};
            char nameBuf[64];
            for (size_t i = 0; i < nFrames; ++i) {
                std::snprintf(nameBuf, sizeof(nameBuf), "/plane_%02zu.jpg", i);
                const std::string planePath = sessionPlanesDir + nameBuf;
                const cv::Mat planeToSave = useAutoCrop ? frames[i](validCropRect) : frames[i];
                if (!cv::imwrite(planePath, planeToSave, planeParams)) {
                    LOGE("[FocusStack] Failed saving aligned plane %s", planePath.c_str());
                }
            }
            seqDumpMs = elapsedMs(tDump);
            LOGI("[FocusStack] dump (seq q95): %zu aligned planes to %s in %lld ms",
                 nFrames, sessionPlanesDir.c_str(), seqDumpMs);
        }

        // 3. Dynamic pyramid depth + half-res adaptive flat-region confidence blending
        const auto tMerge = Clock::now();

        int kPyramidLevels = 4;
        while (kPyramidLevels < 6 &&
               (std::min(refSize.width, refSize.height) >> kPyramidLevels) >= 64) {
            ++kPyramidLevels;
        }

        // 3a. Half-resolution (0.5x) noise-suppressed sharpness maps
        const cv::Size scoreSize(std::max(1, refSize.width / 2), std::max(1, refSize.height / 2));
        const int halfMarginX = invalidMarginX / 2;
        const int halfMarginY = invalidMarginY / 2;
        std::vector<cv::Mat> scoreMaps(nFrames);
        cv::Mat maxScore(scoreSize, CV_32F, cv::Scalar(-1.0f));
        cv::Mat minScore(scoreSize, CV_32F, cv::Scalar(1e30f));
        cv::Mat bestPlaneHalf;
        if (!focusMapOutputPath.empty()) {
            bestPlaneHalf = cv::Mat(scoreSize, CV_8U, cv::Scalar(static_cast<unsigned char>(bestRefIdx)));
        }

        // Reuse scratch Mats across scoring loop iterations to reduce allocator churn
        cv::Mat grayScratch, grayHalfScratch, lapScratch, lapAbsScratch;
        for (size_t i = 0; i < nFrames; ++i) {
            const float motionW = hasShake ? computeMotionQualityWeight(shakeScores[i]) : 1.0f;
            const float sensorW = hasFrameWeights ? std::max(0.25f, frameWeights[i]) : 1.0f;

            cv::Mat scoreMap;
            cv::cvtColor(frames[i], grayScratch, cv::COLOR_BGR2GRAY);
            cv::resize(grayScratch, grayHalfScratch, scoreSize, 0, 0, cv::INTER_AREA);

            cv::GaussianBlur(grayHalfScratch, grayHalfScratch, cv::Size(5, 5), 1.5);
            cv::Laplacian(grayHalfScratch, lapScratch, CV_32F, 3);

            cv::absdiff(lapScratch, cv::Scalar::all(0.0f), lapAbsScratch);
            cv::GaussianBlur(lapAbsScratch, scoreMap, cv::Size(21, 21), 5.0);

            const float prior = motionW * sensorW;
            if (prior < 0.999f) {
                scoreMap *= prior;
            }

            // Suppress Laplacian scores in warped border bands for non-reference frames
            // so stretched edges never trigger the focus mask.
            if (i != refIdx && (halfMarginX > 0 || halfMarginY > 0)) {
                if (halfMarginY > 0) {
                    scoreMap.rowRange(0, halfMarginY).setTo(0.0f);
                    scoreMap.rowRange(scoreSize.height - halfMarginY, scoreSize.height).setTo(0.0f);
                }
                if (halfMarginX > 0) {
                    scoreMap.colRange(0, halfMarginX).setTo(0.0f);
                    scoreMap.colRange(scoreSize.width - halfMarginX, scoreSize.width).setTo(0.0f);
                }
            }

            if (!bestPlaneHalf.empty()) {
                cv::Mat better;
                cv::compare(scoreMap, maxScore, better, cv::CMP_GT);
                bestPlaneHalf.setTo(cv::Scalar(static_cast<unsigned char>(i)), better);
                better.release();
            }
            cv::max(maxScore, scoreMap, maxScore);
            cv::min(minScore, scoreMap, minScore);
            scoreMaps[i] = std::move(scoreMap);
        }
        grayScratch.release();
        grayHalfScratch.release();
        lapScratch.release();
        lapAbsScratch.release();

        if (!bestPlaneHalf.empty()) {
            // Fast 5x5 median regularization removes isolated single-pixel focus speckles
            // on flat walls and hair without blurring real object boundaries.
            cv::medianBlur(bestPlaneHalf, bestPlaneHalf, 5);
        }

        // Standard mode: write focus_map.png now (cropped uniformly if auto-crop active) and free immediately.
        // High-mem mode: hold bestPlaneHalf until merged.jpg finishes saving so merged.jpg returns faster.
        if (!highMemMode && !bestPlaneHalf.empty()) {
            cv::Rect mapCrop(0, 0, bestPlaneHalf.cols, bestPlaneHalf.rows);
            if (useAutoCrop) {
                const int mx = std::clamp(validCropRect.x / 2, 0, bestPlaneHalf.cols - 1);
                const int my = std::clamp(validCropRect.y / 2, 0, bestPlaneHalf.rows - 1);
                const int mw = std::clamp(validCropRect.width / 2, 1, bestPlaneHalf.cols - mx);
                const int mh = std::clamp(validCropRect.height / 2, 1, bestPlaneHalf.rows - my);
                mapCrop = cv::Rect(mx, my, mw, mh);
            }
            if (cv::imwrite(focusMapOutputPath, bestPlaneHalf(mapCrop))) {
                LOGI("[FocusStack] saved focus_map -> %s (%dx%d)",
                     focusMapOutputPath.c_str(), mapCrop.width, mapCrop.height);
            } else {
                LOGE("[FocusStack] failed saving focus_map -> %s", focusMapOutputPath.c_str());
            }
            bestPlaneHalf.release();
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
        // scaled per active lens SensorProfile (e.g. 1.45x ultrawide JN1, 0.85x main OV50H, 1.05x tele OV64B).
        const float noiseFloor = std::max(1.0f, 0.08f * noiseFloorScale * p90Score);
        const float flatContrastThreshold = std::max(0.5f, 0.04f * noiseFloorScale * p90Score);
        const float softmaxTemp = std::max(0.5f, 0.10f * p90Score);
        const float invTemp = 1.0f / softmaxTemp;
        const float uniformWeight = 1.0f / static_cast<float>(nFrames);

        LOGI("[FocusStack] pyrLevels=%d scoreSize=%dx%d p90=%.3f noiseFloor=%.3f(x%.2f) flatThr=%.3f temp=%.3f",
             kPyramidLevels, scoreSize.width, scoreSize.height,
             p90Score, noiseFloor, noiseFloorScale, flatContrastThreshold, softmaxTemp);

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

        // Piecewise-smooth 5x5 median regularization on confidence gate before softening
        {
            cv::Mat confU8;
            edgeConfidence.convertTo(confU8, CV_8U, 255.0);
            cv::medianBlur(confU8, confU8, 5);
            confU8.convertTo(edgeConfidence, CV_32F, 1.0 / 255.0);
        }

        // 3b. Soft confidence weights at 0.5x resolution + halo-tightening erosion near strong edges
        cv::Mat erodeKernel = cv::getStructuringElement(cv::MORPH_ELLIPSE, cv::Size(3, 3));
        std::vector<cv::Mat> rawWeightsHalf(nFrames);
        cv::Mat rawSumHalf(scoreSize, CV_32F, cv::Scalar(0.0f));
        for (size_t i = 0; i < nFrames; ++i) {
            cv::Mat shifted = (scoreMaps[i] - maxScore) * invTemp;
            cv::Mat lowScoreNearEdge;
            cv::compare(scoreMaps[i], maxScore * 0.70f, lowScoreNearEdge, cv::CMP_LT);
            scoreMaps[i].release();

            cv::max(shifted, -30.0f, shifted);
            cv::Mat conf;
            cv::exp(shifted, conf);
            shifted.release();

            // Gently shrink/erode low-score blurred silhouettes next to strong sharp edges
            // so defocused halos cannot bleed outward across crisp object contours.
            cv::Mat strongMask = (edgeConfidence > 0.65f);
            cv::Mat suppressMask;
            cv::bitwise_and(lowScoreNearEdge, strongMask, suppressMask);
            lowScoreNearEdge.release();
            strongMask.release();
            if (cv::countNonZero(suppressMask) > 0) {
                cv::Mat dilatedSuppress;
                cv::dilate(suppressMask, dilatedSuppress, erodeKernel, cv::Point(-1, -1), 1);
                cv::Mat suppressF;
                dilatedSuppress.convertTo(suppressF, CV_32F, 1.0 / 255.0);
                dilatedSuppress.release();
                conf = conf.mul(1.0f - 0.65f * suppressF);
                suppressF.release();
            }
            suppressMask.release();

            rawSumHalf += conf;
            rawWeightsHalf[i] = std::move(conf);
        }
        erodeKernel.release();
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

        // Edge-aware mask smoothing at 0.5x:
        //   - Flat walls (edgeConfidence=0): wide GaussianBlur(21x21, sigma=5.0) over equal 1/nFrames weights.
        //   - Sharp edges (edgeConfidence=1): bilateralFilter(d=9, sigmaColor=0.25, sigmaSpace=7.0)
        //     to preserve crisp transitions without halo bleed.
        std::vector<cv::Mat> baseMasks(nFrames);
        cv::Mat weightSum(refSize, CV_32F, cv::Scalar(0.0f));
        cv::Mat flatWeight = (1.0f - edgeConfidence) * uniformWeight;

        for (size_t i = 0; i < nFrames; ++i) {
            cv::Mat edgeWeight = rawWeightsHalf[i].mul(invRawSumHalf);
            rawWeightsHalf[i].release();

            cv::Mat rawHalfMask = flatWeight + edgeConfidence.mul(edgeWeight);
            edgeWeight.release();

            cv::Mat gaussSmooth, bilateralSmooth;
            cv::GaussianBlur(rawHalfMask, gaussSmooth, cv::Size(21, 21), 5.0);
            cv::bilateralFilter(rawHalfMask, bilateralSmooth, 9, 0.25, 7.0);
            rawHalfMask.release();

            cv::Mat halfMask = gaussSmooth.mul(1.0f - edgeConfidence) +
                               bilateralSmooth.mul(edgeConfidence);
            gaussSmooth.release();
            bilateralSmooth.release();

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

        // 4. Normalize all frames to [0.0f, 1.0f] (photometric gain already applied uniformly to frames[]),
        //    build safe Laplacian pyramids, re-normalize maskPyr[lvl] at every level, and blend.
        std::vector<cv::Mat> blendedPyr(static_cast<size_t>(kPyramidLevels));
        cv::Mat frameFScratch;
        cv::Mat normMaskLvlScratch;
        for (size_t i = 0; i < nFrames; ++i) {
            frames[i].convertTo(frameFScratch, CV_32FC3, 1.0 / 255.0);
            if (!highMemMode) {
                frames[i].release();
            }

            std::vector<cv::Mat> lapPyr = buildLaplacianPyramidSafe(frameFScratch, kPyramidLevels);

            for (int lvl = 0; lvl < kPyramidLevels; ++lvl) {
                cv::divide(maskPyrs[i][lvl], levelWeightSum[lvl] + 1e-6f, normMaskLvlScratch);
                maskPyrs[i][lvl].release();

                cv::Mat weighted = multiplyMask3C(lapPyr[lvl], normMaskLvlScratch);
                lapPyr[lvl].release();

                if (blendedPyr[lvl].empty()) {
                    blendedPyr[lvl] = std::move(weighted);
                } else {
                    blendedPyr[lvl] += weighted;
                }
            }
            maskPyrs[i].clear();
        }
        frameFScratch.release();
        normMaskLvlScratch.release();
        maskPyrs.clear();
        levelWeightSum.clear();
        if (!highMemMode) {
            frames.clear();
        }

        // Safe reconstruction from coarsest level up with explicit prev/target Size
        cv::Mat result = reconstructLaplacianPyramidSafe(blendedPyr);
        blendedPyr.clear();

        // Strictly clamp to [0.0f, 1.0f] and convert back to 8-bit BGR
        result = cv::min(cv::max(result, 0.0f), 1.0f);
        cv::Mat outputU8;
        result.convertTo(outputU8, CV_8UC3, 255.0);
        result.release();

        // Subtle, halo-free luminance-only unsharp mask (sigma=1.0, amount=0.25 in YCrCb)
        // to restore crisp micro-detail since ISP EDGE_MODE is OFF/MINIMAL during capture.
        {
            cv::Mat ycrcb;
            cv::cvtColor(outputU8, ycrcb, cv::COLOR_BGR2YCrCb);
            std::vector<cv::Mat> ch(3);
            cv::split(ycrcb, ch);
            cv::Mat yF, yBlur, ySharp;
            ch[0].convertTo(yF, CV_32F);
            cv::GaussianBlur(yF, yBlur, cv::Size(0, 0), 1.0);
            ySharp = yF + (yF - yBlur) * 0.25f;
            cv::min(cv::max(ySharp, 0.0f), 255.0f, ySharp);
            ySharp.convertTo(ch[0], CV_8U);
            cv::merge(ch, ycrcb);
            cv::cvtColor(ycrcb, outputU8, cv::COLOR_YCrCb2BGR);
        }
        const long long mergeMs = elapsedMs(tMerge);
        LOGI("[FocusStack] merge (adaptive [0,1] %d-level Laplacian pyramid, threads=%d): %lld ms",
             kPyramidLevels, workerThreads, mergeMs);

        const auto tSave = Clock::now();
        const cv::Mat finalToSave = useAutoCrop ? outputU8(validCropRect) : outputU8;
        const bool saved = saveJpeg96(outPath, finalToSave);
        const long long mergedSaveMs = elapsedMs(tSave);
        outputU8.release();
        LOGI("[FocusStack] save(merged.jpg)=%d (%dx%d) in %lld ms",
             saved ? 1 : 0, validCropRect.width, validCropRect.height, mergedSaveMs);

        // High-mem mode: write aligned preview planes (JPEG q95) in parallel + focus_map.png
        // right after merged.jpg is flushed so zero race conditions exist on meta.json/sizeBytes.
        long long postDumpMs = 0;
        if (highMemMode && !sessionPlanesDir.empty()) {
            const auto tDump = Clock::now();
            const std::vector<int> planeParams = {cv::IMWRITE_JPEG_QUALITY, 95};
            cv::parallel_for_(cv::Range(0, static_cast<int>(nFrames)), [&](const cv::Range& range) {
                char nameBuf[64];
                for (int idx = range.start; idx < range.end; ++idx) {
                    std::snprintf(nameBuf, sizeof(nameBuf), "/plane_%02d.jpg", idx);
                    const std::string planePath = sessionPlanesDir + nameBuf;
                    const cv::Mat& srcFrame = frames[static_cast<size_t>(idx)];
                    const cv::Mat planeToSave = useAutoCrop ? srcFrame(validCropRect) : srcFrame;
                    if (!cv::imwrite(planePath, planeToSave, planeParams)) {
                        LOGE("[FocusStack] Failed saving aligned plane %s", planePath.c_str());
                    }
                }
            });
            postDumpMs += elapsedMs(tDump);
            LOGI("[FocusStack] dump (parallel q95, threads=%d): %zu planes to %s in %lld ms",
                 workerThreads, nFrames, sessionPlanesDir.c_str(), postDumpMs);
        }
        frames.clear();

        if (!bestPlaneHalf.empty()) {
            const auto tMap = Clock::now();
            cv::Rect mapCrop(0, 0, bestPlaneHalf.cols, bestPlaneHalf.rows);
            if (useAutoCrop) {
                const int mx = std::clamp(validCropRect.x / 2, 0, bestPlaneHalf.cols - 1);
                const int my = std::clamp(validCropRect.y / 2, 0, bestPlaneHalf.rows - 1);
                const int mw = std::clamp(validCropRect.width / 2, 1, bestPlaneHalf.cols - mx);
                const int mh = std::clamp(validCropRect.height / 2, 1, bestPlaneHalf.rows - my);
                mapCrop = cv::Rect(mx, my, mw, mh);
            }
            if (cv::imwrite(focusMapOutputPath, bestPlaneHalf(mapCrop))) {
                const long long mapMs = elapsedMs(tMap);
                postDumpMs += mapMs;
                LOGI("[FocusStack] saved focus_map -> %s (%dx%d) in %lld ms",
                     focusMapOutputPath.c_str(), mapCrop.width, mapCrop.height, mapMs);
            } else {
                LOGE("[FocusStack] failed saving focus_map -> %s", focusMapOutputPath.c_str());
            }
            bestPlaneHalf.release();
        }

        const long long totalSaveMs = mergedSaveMs + seqDumpMs + postDumpMs;
        writeTimingsOut(env, timingsOutJni, loadMs, alignMs, mergeMs, totalSaveMs);
        PERFI("[FocusStack] frames=%zu threads=%d highMem=%d crop=%d | load=%lldms align=%lldms merge=%lldms save=%lldms total=%lldms",
              nFrames, workerThreads, highMemMode ? 1 : 0, useAutoCrop ? 1 : 0,
              loadMs, alignMs, mergeMs, totalSaveMs, elapsedMs(tTotal));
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
Java_com_arnab_stackcam_NativeStacker_alignAndFocusStackYuv(
    JNIEnv* env,
    jobject /* thiz */,
    jobjectArray yBuffersArray,
    jobjectArray uBuffersArray,
    jobjectArray vBuffersArray,
    jint widthJni,
    jint heightJni,
    jstring outputPath,
    jfloatArray imuHomographiesArray,
    jfloatArray shakeScoresArray,
    jfloatArray frameWeightsArray,
    jstring deghostMaskPathJni,
    jstring sessionPlanesDirJni,
    jstring focusMapOutputPathJni,
    jint workerThreadsJni,
    jboolean highMemModeJni,
    jlongArray timingsOutJni,
    jfloat noiseFloorScaleJni,
    jfloat alignRoiMarginJni,
    jfloat maxScaleDeltaJni,
    jint targetOutputWidthJni,
    jint targetOutputHeightJni
) {
    const auto tTotal = Clock::now();
    try {
        const int workerThreads = std::clamp(static_cast<int>(workerThreadsJni), 2, 6);
        const bool highMemMode = (highMemModeJni == JNI_TRUE);
        const float noiseFloorScale = std::clamp(static_cast<float>(noiseFloorScaleJni), 0.4f, 3.0f);
        const double alignRoiMargin = std::clamp(static_cast<double>(alignRoiMarginJni), 0.05, 0.30);
        const double maxScaleDelta = std::clamp(static_cast<double>(maxScaleDeltaJni), 0.04, 0.20);
        const int targetOutW = static_cast<int>(targetOutputWidthJni);
        const int targetOutH = static_cast<int>(targetOutputHeightJni);
        const int w = static_cast<int>(widthJni);
        const int h = static_cast<int>(heightJni);
        cv::setNumThreads(workerThreads);

        if (yBuffersArray == nullptr || uBuffersArray == nullptr || vBuffersArray == nullptr || w < 16 || h < 16) {
            return JNI_FALSE;
        }
        const jsize count = env->GetArrayLength(yBuffersArray);
        if (count < 2) return JNI_FALSE;
        const size_t nFrames = static_cast<size_t>(count);

        const std::string outPath = jstringToStdString(env, outputPath);
        const std::vector<float> imuH = jfloatArrayToVector(env, imuHomographiesArray);
        const std::vector<float> shakeScores = jfloatArrayToVector(env, shakeScoresArray);
        const std::vector<float> frameWeights = jfloatArrayToVector(env, frameWeightsArray);
        const std::string deghostMaskPath = jstringToStdString(env, deghostMaskPathJni);
        const std::string sessionPlanesDir = jstringToStdString(env, sessionPlanesDirJni);
        const std::string focusMapOutputPath = jstringToStdString(env, focusMapOutputPathJni);

        LOGI("[FocusStackYUV] start: frames=%zu (%dx%d) threads=%d highMem=%d noise=%.2f roi=%.2f scale=%.2f",
             nFrames, w, h, workerThreads, highMemMode ? 1 : 0, noiseFloorScale, alignRoiMargin, maxScaleDelta);

        const auto tLoad = Clock::now();
        const cv::Size refSize(w, h);
        std::vector<cv::Mat> yPlanes(nFrames);
        std::vector<const unsigned char*> uPtrs(nFrames, nullptr);
        std::vector<const unsigned char*> vPtrs(nFrames, nullptr);
        const size_t yBytes = static_cast<size_t>(w) * static_cast<size_t>(h);
        const size_t uvBytes = static_cast<size_t>(w / 2) * static_cast<size_t>(h / 2);

        for (size_t i = 0; i < nFrames; ++i) {
            jobject yObj = env->GetObjectArrayElement(yBuffersArray, static_cast<jsize>(i));
            jobject uObj = env->GetObjectArrayElement(uBuffersArray, static_cast<jsize>(i));
            jobject vObj = env->GetObjectArrayElement(vBuffersArray, static_cast<jsize>(i));
            auto* yPtr = static_cast<unsigned char*>(yObj ? env->GetDirectBufferAddress(yObj) : nullptr);
            auto* uPtr = static_cast<unsigned char*>(uObj ? env->GetDirectBufferAddress(uObj) : nullptr);
            auto* vPtr = static_cast<unsigned char*>(vObj ? env->GetDirectBufferAddress(vObj) : nullptr);
            if (yObj) env->DeleteLocalRef(yObj);
            if (uObj) env->DeleteLocalRef(uObj);
            if (vObj) env->DeleteLocalRef(vObj);
            if (yPtr == nullptr || uPtr == nullptr || vPtr == nullptr) {
                LOGE("[FocusStackYUV] Null DirectByteBuffer address at frame %zu", i);
                return JNI_FALSE;
            }
            // Zero-copy view of Y plane directly as grayscale
            yPlanes[i] = cv::Mat(h, w, CV_8UC1, yPtr);
            uPtrs[i] = uPtr;
            vPtrs[i] = vPtr;
        }
        const long long loadMs = elapsedMs(tLoad);

        const size_t refIdx = nFrames / 2;
        const bool hasImu = (imuH.size() == nFrames * 9);
        const bool hasShake = (shakeScores.size() == nFrames);
        const bool hasFrameWeights = (frameWeights.size() == nFrames);
        size_t bestRefIdx = refIdx;
        if (hasFrameWeights) {
            float bestW = -1.0f;
            for (size_t i = 0; i < nFrames; ++i) {
                if (frameWeights[i] > bestW) { bestW = frameWeights[i]; bestRefIdx = i; }
            }
        }

        // 2. Align using direct Y-plane grayscale (ZERO cv::cvtColor BGR2GRAY!)
        const auto tAlign = Clock::now();
        constexpr int kMaxAlignWidth = 1280;
        const double scaleFactor = (w > kMaxAlignWidth)
            ? static_cast<double>(kMaxAlignWidth) / static_cast<double>(w)
            : 1.0;

        auto makeYSmall = [&](const cv::Mat& yFull) -> cv::Mat {
            if (scaleFactor < 0.999) {
                cv::Mat small;
                cv::resize(yFull, small, cv::Size(), scaleFactor, scaleFactor, cv::INTER_AREA);
                return small;
            }
            return yFull;
        };

        cv::Ptr<cv::ORB> orb = cv::ORB::create(1500);
        cv::Ptr<cv::BFMatcher> matcher = cv::BFMatcher::create(cv::NORM_HAMMING, false);
        std::vector<cv::Mat> cumulativeAffine(nFrames);
        cumulativeAffine[refIdx] = cv::Mat::eye(3, 3, CV_64F);

        cv::Mat prevSmall = makeYSmall(yPlanes[refIdx]);
        for (size_t i = refIdx + 1; i < nFrames; ++i) {
            cv::Mat currSmall = makeYSmall(yPlanes[i]);
            AlignTransformResult pair = alignPairTransform(
                prevSmall, currSmall, refSize, scaleFactor, orb, matcher, alignRoiMargin, maxScaleDelta
            );
            cumulativeAffine[i] = cumulativeAffine[i - 1] * pair.matrix3x3;
            prevSmall = std::move(currSmall);
        }
        prevSmall.release();

        if (refIdx > 0) {
            cv::Mat nextSmall = makeYSmall(yPlanes[refIdx]);
            for (size_t step = refIdx; step-- > 0;) {
                cv::Mat currSmall = makeYSmall(yPlanes[step]);
                AlignTransformResult pair = alignPairTransform(
                    nextSmall, currSmall, refSize, scaleFactor, orb, matcher, alignRoiMargin, maxScaleDelta
                );
                cumulativeAffine[step] = cumulativeAffine[step + 1] * pair.matrix3x3;
                nextSmall = std::move(currSmall);
            }
            nextSmall.release();
        }

        // Convert I420 -> BGR once and apply single final warpAffine per frame
        int invalidMarginX = 0, invalidMarginY = 0;
        int cropLeft = 0, cropTop = 0, cropRight = w, cropBottom = h;
        bool anyWarped = false;
        std::vector<cv::Mat> frames(nFrames);
        cv::Mat i420Scratch(h + h / 2, w, CV_8UC1);

        for (size_t i = 0; i < nFrames; ++i) {
            std::memcpy(i420Scratch.data, yPlanes[i].data, yBytes);
            std::memcpy(i420Scratch.data + yBytes, uPtrs[i], uvBytes);
            std::memcpy(i420Scratch.data + yBytes + uvBytes, vPtrs[i], uvBytes);
            cv::Mat bgr;
            cv::cvtColor(i420Scratch, bgr, cv::COLOR_YUV2BGR_I420);

            if (i != refIdx) {
                double cs = 1.0, ca = 0.0, tx = 0.0, ty = 0.0;
                const double cumScaleMargin = std::min(0.25, maxScaleDelta * 1.4);
                if (checkAffineBounds(cumulativeAffine[i], refSize,
                                      1.0 - cumScaleMargin, 1.0 + cumScaleMargin, 8.0, 0.12,
                                      cs, ca, tx, ty)) {
                    const cv::Mat& m = cumulativeAffine[i];
                    const double fw = static_cast<double>(w - 1);
                    const double fh = static_cast<double>(h - 1);
                    auto mapPt = [&](double x, double y) -> cv::Point2d {
                        return cv::Point2d(
                            m.at<double>(0, 0) * x + m.at<double>(0, 1) * y + m.at<double>(0, 2),
                            m.at<double>(1, 0) * x + m.at<double>(1, 1) * y + m.at<double>(1, 2)
                        );
                    };
                    const cv::Point2d tl = mapPt(0.0, 0.0), tr = mapPt(fw, 0.0);
                    const cv::Point2d bl = mapPt(0.0, fh), br = mapPt(fw, fh);
                    const double leftIn = std::max({0.0, tl.x, bl.x});
                    const double rightIn = std::max({0.0, fw - tr.x, fw - br.x});
                    const double topIn = std::max({0.0, tl.y, tr.y});
                    const double botIn = std::max({0.0, fh - bl.y, fh - br.y});
                    invalidMarginX = std::max(invalidMarginX, static_cast<int>(std::ceil(std::max(leftIn, rightIn))));
                    invalidMarginY = std::max(invalidMarginY, static_cast<int>(std::ceil(std::max(topIn, botIn))));
                    cropLeft = std::max(cropLeft, static_cast<int>(std::ceil(leftIn)));
                    cropTop = std::max(cropTop, static_cast<int>(std::ceil(topIn)));
                    cropRight = std::min(cropRight, w - static_cast<int>(std::ceil(rightIn)));
                    cropBottom = std::min(cropBottom, h - static_cast<int>(std::ceil(botIn)));
                    anyWarped = true;

                    cv::Mat m2x3, warped;
                    m(cv::Rect(0, 0, 3, 2)).convertTo(m2x3, CV_64F);
                    cv::warpAffine(bgr, warped, m2x3, refSize, cv::INTER_LINEAR,
                                   (cs >= 1.0) ? cv::BORDER_REPLICATE : cv::BORDER_REFLECT_101);
                    bgr = std::move(warped);
                    // Also warp Y plane directly for zero-BGR2GRAY Laplacian scoring below
                    cv::Mat yWarped;
                    cv::warpAffine(yPlanes[i], yWarped, m2x3, refSize, cv::INTER_LINEAR,
                                   (cs >= 1.0) ? cv::BORDER_REPLICATE : cv::BORDER_REFLECT_101);
                    yPlanes[i] = std::move(yWarped);
                }
            }
            frames[i] = std::move(bgr);
        }
        i420Scratch.release();
        cumulativeAffine.clear();

        invalidMarginX = std::min(invalidMarginX, w / 8);
        invalidMarginY = std::min(invalidMarginY, h / 8);
        cv::Rect validCropRect(0, 0, w, h);
        bool useAutoCrop = false;
        if (anyWarped) {
            constexpr int kPad = 4;
            if (cropLeft > 0) cropLeft += kPad;
            if (cropTop > 0) cropTop += kPad;
            if (cropRight < w) cropRight -= kPad;
            if (cropBottom < h) cropBottom -= kPad;
            cropLeft = std::clamp(cropLeft, 0, w - 1);
            cropTop = std::clamp(cropTop, 0, h - 1);
            cropRight = std::clamp(cropRight, cropLeft + 1, w);
            cropBottom = std::clamp(cropBottom, cropTop + 1, h);
            const double areaRatio = (static_cast<double>(cropRight - cropLeft) * (cropBottom - cropTop)) /
                                     (static_cast<double>(w) * h);
            if (areaRatio >= 0.75 && (cropRight - cropLeft < w || cropBottom - cropTop < h)) {
                validCropRect = cv::Rect(cropLeft, cropTop, cropRight - cropLeft, cropBottom - cropTop);
                useAutoCrop = true;
            }
        }
        const long long alignMs = elapsedMs(tAlign);

        // Optional INTER_AREA downsample for MID tier (e.g. 50MP->24MP, 64MP->32MP)
        cv::Size blendSize = refSize;
        if (targetOutW > 0 && targetOutH > 0 && (targetOutW < w || targetOutH < h)) {
            const double sx = static_cast<double>(targetOutW) / static_cast<double>(w);
            const double sy = static_cast<double>(targetOutH) / static_cast<double>(h);
            blendSize = cv::Size(targetOutW, targetOutH);
            for (size_t i = 0; i < nFrames; ++i) {
                cv::Mat downBgr, downY;
                cv::resize(frames[i], downBgr, blendSize, 0, 0, cv::INTER_AREA);
                cv::resize(yPlanes[i], downY, blendSize, 0, 0, cv::INTER_AREA);
                frames[i] = std::move(downBgr);
                yPlanes[i] = std::move(downY);
            }
            if (useAutoCrop) {
                const int cx = std::clamp(static_cast<int>(validCropRect.x * sx), 0, targetOutW - 1);
                const int cy = std::clamp(static_cast<int>(validCropRect.y * sy), 0, targetOutH - 1);
                const int cw = std::clamp(static_cast<int>(validCropRect.width * sx), 1, targetOutW - cx);
                const int ch = std::clamp(static_cast<int>(validCropRect.height * sy), 1, targetOutH - cy);
                validCropRect = cv::Rect(cx, cy, cw, ch);
            } else {
                validCropRect = cv::Rect(0, 0, targetOutW, targetOutH);
            }
            invalidMarginX = static_cast<int>(invalidMarginX * sx);
            invalidMarginY = static_cast<int>(invalidMarginY * sy);
        }
        const cv::Size activeRefSize = blendSize;

        // Dump planes sequentially on Standard RAM before merge
        // Standard low-RAM mode: apply photometric gain matching [0.90, 1.10] before saving planes
        // AND before pyramid blending so both merged.jpg and refocusable planes match identically.
        const int pMxEarly = std::clamp(static_cast<int>(refSize.width * alignRoiMargin), 0, refSize.width / 3);
        const int pMyEarly = std::clamp(static_cast<int>(refSize.height * alignRoiMargin), 0, refSize.height / 3);
        const cv::Rect photoRoiEarly(pMxEarly, pMyEarly, refSize.width - 2 * pMxEarly, refSize.height - 2 * pMyEarly);
        const cv::Scalar refMeanEarly = cv::mean(frames[bestRefIdx](photoRoiEarly));
        for (size_t i = 0; i < nFrames; ++i) {
            if (i == bestRefIdx) continue;
            const cv::Scalar fMean = cv::mean(frames[i](photoRoiEarly));
            const double gb = (fMean[0] > 1.0) ? std::clamp(refMeanEarly[0] / fMean[0], 0.90, 1.10) : 1.0;
            const double gg = (fMean[1] > 1.0) ? std::clamp(refMeanEarly[1] / fMean[1], 0.90, 1.10) : 1.0;
            const double gr = (fMean[2] > 1.0) ? std::clamp(refMeanEarly[2] / fMean[2], 0.90, 1.10) : 1.0;
            if (std::abs(gb - 1.0) > 0.005 || std::abs(gg - 1.0) > 0.005 || std::abs(gr - 1.0) > 0.005) {
                cv::multiply(frames[i], cv::Scalar(gb, gg, gr), frames[i]);
            }
        }

        long long seqDumpMs = 0;
        if (!highMemMode && !sessionPlanesDir.empty()) {
            const auto tDump = Clock::now();
            std::vector<int> pParams = {cv::IMWRITE_JPEG_QUALITY, 95};
            char nameBuf[64];
            for (size_t i = 0; i < nFrames; ++i) {
                std::snprintf(nameBuf, sizeof(nameBuf), "/plane_%02zu.jpg", i);
                cv::imwrite(sessionPlanesDir + nameBuf, useAutoCrop ? frames[i](validCropRect) : frames[i], pParams);
            }
            seqDumpMs = elapsedMs(tDump);
        }

        // 3. Direct Y-plane 0.5x Laplacian sharpness scoring + 5x5 median regularization
        const auto tMerge = Clock::now();
        int kPyramidLevels = 4;
        while (kPyramidLevels < 6 && (std::min(activeRefSize.width, activeRefSize.height) >> kPyramidLevels) >= 64) ++kPyramidLevels;
        const cv::Size scoreSize(std::max(1, activeRefSize.width / 2), std::max(1, activeRefSize.height / 2));
        const int halfMx = invalidMarginX / 2, halfMy = invalidMarginY / 2;
        std::vector<cv::Mat> scoreMaps(nFrames);
        cv::Mat maxScore(scoreSize, CV_32F, cv::Scalar(-1.0f));
        cv::Mat minScore(scoreSize, CV_32F, cv::Scalar(1e30f));
        cv::Mat bestPlaneHalf;
        if (!focusMapOutputPath.empty()) {
            bestPlaneHalf = cv::Mat(scoreSize, CV_8U, cv::Scalar(static_cast<unsigned char>(bestRefIdx)));
        }

        cv::Mat grayHalfS, lapS, lapAbsS;
        for (size_t i = 0; i < nFrames; ++i) {
            const float motionW = hasShake ? computeMotionQualityWeight(shakeScores[i]) : 1.0f;
            const float sensorW = hasFrameWeights ? std::max(0.25f, frameWeights[i]) : 1.0f;
            cv::Mat scoreMap;
            cv::resize(yPlanes[i], grayHalfS, scoreSize, 0, 0, cv::INTER_AREA);
            cv::GaussianBlur(grayHalfS, grayHalfS, cv::Size(5, 5), 1.5);
            cv::Laplacian(grayHalfS, lapS, CV_32F, 3);
            cv::absdiff(lapS, cv::Scalar::all(0.0f), lapAbsS);
            cv::GaussianBlur(lapAbsS, scoreMap, cv::Size(21, 21), 5.0);
            const float prior = motionW * sensorW;
            if (prior < 0.999f) scoreMap *= prior;
            if (i != refIdx && (halfMx > 0 || halfMy > 0)) {
                if (halfMy > 0) {
                    scoreMap.rowRange(0, halfMy).setTo(0.0f);
                    scoreMap.rowRange(scoreSize.height - halfMy, scoreSize.height).setTo(0.0f);
                }
                if (halfMx > 0) {
                    scoreMap.colRange(0, halfMx).setTo(0.0f);
                    scoreMap.colRange(scoreSize.width - halfMx, scoreSize.width).setTo(0.0f);
                }
            }
            if (!bestPlaneHalf.empty()) {
                cv::Mat better;
                cv::compare(scoreMap, maxScore, better, cv::CMP_GT);
                bestPlaneHalf.setTo(cv::Scalar(static_cast<unsigned char>(i)), better);
            }
            cv::max(maxScore, scoreMap, maxScore);
            cv::min(minScore, scoreMap, minScore);
            scoreMaps[i] = std::move(scoreMap);
        }
        grayHalfS.release();
        lapS.release();
        lapAbsS.release();
        yPlanes.clear();

        if (!bestPlaneHalf.empty()) cv::medianBlur(bestPlaneHalf, bestPlaneHalf, 5);
        if (!highMemMode && !bestPlaneHalf.empty()) {
            cv::Rect mc(0, 0, bestPlaneHalf.cols, bestPlaneHalf.rows);
            if (useAutoCrop) {
                mc = cv::Rect(
                    std::clamp(validCropRect.x / 2, 0, bestPlaneHalf.cols - 1),
                    std::clamp(validCropRect.y / 2, 0, bestPlaneHalf.rows - 1),
                    std::clamp(validCropRect.width / 2, 1, bestPlaneHalf.cols - validCropRect.x / 2),
                    std::clamp(validCropRect.height / 2, 1, bestPlaneHalf.rows - validCropRect.y / 2)
                );
            }
            cv::imwrite(focusMapOutputPath, bestPlaneHalf(mc));
            bestPlaneHalf.release();
        }

        // Adaptive noise floor + 5x5 median-regularized edgeConfidence
        std::vector<float> sampled;
        for (int y = 0; y < scoreSize.height; y += 4) {
            const float* r = maxScore.ptr<float>(y);
            for (int x = 0; x < scoreSize.width; x += 4) sampled.push_back(r[x]);
        }
        float p90 = 1.0f;
        if (!sampled.empty()) {
            const size_t idx = std::min(sampled.size() - 1, static_cast<size_t>(sampled.size() * 0.90));
            std::nth_element(sampled.begin(), sampled.begin() + static_cast<std::ptrdiff_t>(idx), sampled.end());
            p90 = sampled[idx];
        }
        const float noiseFloor = std::max(1.0f, 0.08f * noiseFloorScale * p90);
        const float flatThr = std::max(0.5f, 0.04f * noiseFloorScale * p90);
        const float invTemp = 1.0f / std::max(0.5f, 0.10f * p90);
        const float uniformW = 1.0f / static_cast<float>(nFrames);

        cv::Mat magGate = (maxScore - noiseFloor) * (1.0f / std::max(noiseFloor, 1e-4f));
        cv::min(cv::max(magGate, 0.0f), 1.0f, magGate);
        cv::Mat diffGate = ((maxScore - minScore) - flatThr) * (1.0f / std::max(flatThr, 1e-4f));
        cv::min(cv::max(diffGate, 0.0f), 1.0f, diffGate);
        cv::Mat edgeConfidence = magGate.mul(diffGate);
        {
            cv::Mat cU8;
            edgeConfidence.convertTo(cU8, CV_8U, 255.0);
            cv::medianBlur(cU8, cU8, 5);
            cU8.convertTo(edgeConfidence, CV_32F, 1.0 / 255.0);
        }

        std::vector<cv::Mat> rawWeightsHalf(nFrames);
        cv::Mat rawSumHalf(scoreSize, CV_32F, cv::Scalar(0.0f));
        for (size_t i = 0; i < nFrames; ++i) {
            cv::Mat shifted = (scoreMaps[i] - maxScore) * invTemp;
            scoreMaps[i].release();
            cv::max(shifted, -30.0f, shifted);
            cv::Mat conf;
            cv::exp(shifted, conf);
            rawSumHalf += conf;
            rawWeightsHalf[i] = std::move(conf);
        }
        cv::Mat invRawSumHalf;
        cv::divide(1.0f, rawSumHalf + 1e-6f, invRawSumHalf);

        cv::Mat movingMaskF;
        if (!deghostMaskPath.empty()) {
            cv::Mat mg = cv::imread(deghostMaskPath, cv::IMREAD_GRAYSCALE);
            if (!mg.empty()) {
                cv::resize(mg, mg, activeRefSize, 0, 0, cv::INTER_LINEAR);
                mg.convertTo(movingMaskF, CV_32F, 1.0 / 255.0);
            }
        }

        std::vector<cv::Mat> baseMasks(nFrames);
        cv::Mat weightSum(activeRefSize, CV_32F, cv::Scalar(0.0f));
        cv::Mat flatW = (1.0f - edgeConfidence) * uniformW;
        for (size_t i = 0; i < nFrames; ++i) {
            cv::Mat rawHalf = flatW + edgeConfidence.mul(rawWeightsHalf[i].mul(invRawSumHalf));
            rawWeightsHalf[i].release();
            cv::Mat gs, bs;
            cv::GaussianBlur(rawHalf, gs, cv::Size(21, 21), 5.0);
            cv::bilateralFilter(rawHalf, bs, 9, 0.25, 7.0);
            cv::Mat halfM = gs.mul(1.0f - edgeConfidence) + bs.mul(edgeConfidence);
            cv::Mat fullM;
            cv::resize(halfM, fullM, activeRefSize, 0, 0, cv::INTER_LINEAR);
            if (!movingMaskF.empty()) {
                fullM = fullM.mul(1.0f - movingMaskF) + movingMaskF * ((i == bestRefIdx) ? 1.0f : 0.0f);
            }
            weightSum += fullM;
            baseMasks[i] = std::move(fullM);
        }
        cv::Mat denomBase = weightSum + 1e-6f;

        std::vector<std::vector<cv::Mat>> maskPyrs(nFrames);
        std::vector<cv::Mat> levelWeightSum(static_cast<size_t>(kPyramidLevels));
        for (size_t i = 0; i < nFrames; ++i) {
            cv::Mat nm;
            cv::divide(baseMasks[i], denomBase, nm);
            baseMasks[i].release();
            maskPyrs[i] = buildGaussianPyramid(nm, kPyramidLevels);
            for (int lvl = 0; lvl < kPyramidLevels; ++lvl) {
                if (levelWeightSum[lvl].empty()) levelWeightSum[lvl] = maskPyrs[i][lvl].clone();
                else levelWeightSum[lvl] += maskPyrs[i][lvl];
            }
        }

        // Photometric gain/color matching in central valid ROI [0.90, 1.10] applied directly to frames[]
        // BEFORE pyramid blending and saving planes/plane_XX.jpg so refocus scrubbing has zero drift.
        const int pMx = std::clamp(static_cast<int>(activeRefSize.width * alignRoiMargin), 0, activeRefSize.width / 3);
        const int pMy = std::clamp(static_cast<int>(activeRefSize.height * alignRoiMargin), 0, activeRefSize.height / 3);
        const cv::Rect photoRoi(pMx, pMy, activeRefSize.width - 2 * pMx, activeRefSize.height - 2 * pMy);
        const cv::Scalar refMean = cv::mean(frames[bestRefIdx](photoRoi));
        for (size_t i = 0; i < nFrames; ++i) {
            if (i == bestRefIdx) continue;
            const cv::Scalar fm = cv::mean(frames[i](photoRoi));
            const double gb = (fm[0] > 1.0) ? std::clamp(refMean[0] / fm[0], 0.90, 1.10) : 1.0;
            const double gg = (fm[1] > 1.0) ? std::clamp(refMean[1] / fm[1], 0.90, 1.10) : 1.0;
            const double gr = (fm[2] > 1.0) ? std::clamp(refMean[2] / fm[2], 0.90, 1.10) : 1.0;
            if (std::abs(gb - 1.0) > 0.005 || std::abs(gg - 1.0) > 0.005 || std::abs(gr - 1.0) > 0.005) {
                cv::multiply(frames[i], cv::Scalar(gb, gg, gr), frames[i]);
            }
        }

        std::vector<cv::Mat> blendedPyr(static_cast<size_t>(kPyramidLevels));
        cv::Mat frameFS, normMS;
        for (size_t i = 0; i < nFrames; ++i) {
            frames[i].convertTo(frameFS, CV_32FC3, 1.0 / 255.0);
            if (!highMemMode) frames[i].release();
            std::vector<cv::Mat> lapPyr = buildLaplacianPyramidSafe(frameFS, kPyramidLevels);
            for (int lvl = 0; lvl < kPyramidLevels; ++lvl) {
                cv::divide(maskPyrs[i][lvl], levelWeightSum[lvl] + 1e-6f, normMS);
                maskPyrs[i][lvl].release();
                cv::Mat weighted = multiplyMask3C(lapPyr[lvl], normMS);
                if (blendedPyr[lvl].empty()) blendedPyr[lvl] = std::move(weighted);
                else blendedPyr[lvl] += weighted;
            }
        }
        cv::Mat result = reconstructLaplacianPyramidSafe(blendedPyr);
        result = cv::min(cv::max(result, 0.0f), 1.0f);
        cv::Mat outputU8;
        result.convertTo(outputU8, CV_8UC3, 255.0);

        // Final subtle luminance-only unsharp mask (sigma=1.0, amount=0.25)
        {
            cv::Mat ycrcb;
            cv::cvtColor(outputU8, ycrcb, cv::COLOR_BGR2YCrCb);
            std::vector<cv::Mat> ch(3);
            cv::split(ycrcb, ch);
            cv::Mat yF, yBlur, ySharp;
            ch[0].convertTo(yF, CV_32F);
            cv::GaussianBlur(yF, yBlur, cv::Size(0, 0), 1.0);
            ySharp = yF + (yF - yBlur) * 0.25f;
            cv::min(cv::max(ySharp, 0.0f), 255.0f, ySharp);
            ySharp.convertTo(ch[0], CV_8U);
            cv::merge(ch, ycrcb);
            cv::cvtColor(ycrcb, outputU8, cv::COLOR_YCrCb2BGR);
        }
        const long long mergeMs = elapsedMs(tMerge);

        const auto tSave = Clock::now();
        const bool saved = saveJpeg96(outPath, useAutoCrop ? outputU8(validCropRect) : outputU8);
        const long long mergedSaveMs = elapsedMs(tSave);
        long long postDumpMs = 0;

        if (highMemMode && !sessionPlanesDir.empty()) {
            const auto tDump = Clock::now();
            const std::vector<int> pParams = {cv::IMWRITE_JPEG_QUALITY, 95};
            cv::parallel_for_(cv::Range(0, static_cast<int>(nFrames)), [&](const cv::Range& range) {
                char nameBuf[64];
                for (int idx = range.start; idx < range.end; ++idx) {
                    std::snprintf(nameBuf, sizeof(nameBuf), "/plane_%02d.jpg", idx);
                    const cv::Mat& src = frames[static_cast<size_t>(idx)];
                    cv::imwrite(sessionPlanesDir + nameBuf, useAutoCrop ? src(validCropRect) : src, pParams);
                }
            });
            postDumpMs += elapsedMs(tDump);
        }
        frames.clear();
        if (!bestPlaneHalf.empty()) {
            const auto tMap = Clock::now();
            cv::Rect mc(0, 0, bestPlaneHalf.cols, bestPlaneHalf.rows);
            if (useAutoCrop) {
                mc = cv::Rect(
                    std::clamp(validCropRect.x / 2, 0, bestPlaneHalf.cols - 1),
                    std::clamp(validCropRect.y / 2, 0, bestPlaneHalf.rows - 1),
                    std::clamp(validCropRect.width / 2, 1, bestPlaneHalf.cols - validCropRect.x / 2),
                    std::clamp(validCropRect.height / 2, 1, bestPlaneHalf.rows - validCropRect.y / 2)
                );
            }
            cv::imwrite(focusMapOutputPath, bestPlaneHalf(mc));
            postDumpMs += elapsedMs(tMap);
        }

        const long long totalSaveMs = mergedSaveMs + seqDumpMs + postDumpMs;
        writeTimingsOut(env, timingsOutJni, loadMs, alignMs, mergeMs, totalSaveMs);
        PERFI("[FocusStackYUV] frames=%zu threads=%d highMem=%d crop=%d | load=%lldms align=%lldms merge=%lldms save=%lldms total=%lldms",
              nFrames, workerThreads, highMemMode ? 1 : 0, useAutoCrop ? 1 : 0,
              loadMs, alignMs, mergeMs, totalSaveMs, elapsedMs(tTotal));
        return saved ? JNI_TRUE : JNI_FALSE;
    } catch (const cv::Exception& e) {
        LOGE("OpenCV exception in alignAndFocusStackYuv: %s", e.what());
        return JNI_FALSE;
    } catch (const std::exception& e) {
        LOGE("Std exception in alignAndFocusStackYuv: %s", e.what());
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
    jstring deghostMaskPathJni,
    jint workerThreadsJni,
    jlongArray timingsOutJni
) {
    const auto tTotal = Clock::now();
    try {
        const int workerThreads = std::clamp(static_cast<int>(workerThreadsJni), 2, 6);
        cv::setNumThreads(workerThreads);

        const std::vector<std::string> paths = jstringArrayToVector(env, imagePaths);
        const std::string outPath = jstringToStdString(env, outputPath);
        const std::string darkPath = jstringToStdString(env, darkFramePath);
        const std::vector<float> imuH = jfloatArrayToVector(env, imuHomographiesArray);
        const std::vector<float> shakeScores = jfloatArrayToVector(env, shakeScoresArray);
        const std::vector<float> frameWeights = jfloatArrayToVector(env, frameWeightsArray);
        const std::string deghostMaskPath = jstringToStdString(env, deghostMaskPathJni);

        LOGI("[ExposureStack] start: paths=%zu mode=%d threads=%d",
             paths.size(), static_cast<int>(mode), workerThreads);

        if (paths.empty() || outPath.empty()) return JNI_FALSE;
        if (paths.size() == 1) return copyFileBinary(paths[0], outPath) ? JNI_TRUE : JNI_FALSE;

        const auto tLoad = Clock::now();
        cv::Size refSize;
        std::vector<cv::Mat> frames = loadFrames(paths, refSize);
        const long long loadMs = elapsedMs(tLoad);
        LOGI("[ExposureStack] load: %zu frames (%dx%d) mode=%d in %lld ms",
             frames.size(), refSize.width, refSize.height, static_cast<int>(mode), loadMs);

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
        const long long alignMs = elapsedMs(tAlign);
        LOGI("[ExposureStack] align: %lld ms", alignMs);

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

        const long long mergeMs = elapsedMs(tMerge);
        const auto tSave = Clock::now();
        const bool saved = saveJpeg96(outPath, outputU8);
        const long long saveMs = elapsedMs(tSave);
        writeTimingsOut(env, timingsOutJni, loadMs, alignMs, mergeMs, saveMs);
        PERFI("[ExposureStack] frames=%zu mode=%d threads=%d | load=%lldms align=%lldms merge=%lldms save=%lldms total=%lldms",
              paths.size(), static_cast<int>(mode), workerThreads,
              loadMs, alignMs, mergeMs, saveMs, elapsedMs(tTotal));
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
