package com.bikefit.ai.camera

import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions

class PoseAnalyzer(
    private val angle: CameraAngle,
    private val onPoseDetected: (AnglePose?, Int, Int) -> Unit
) : ImageAnalysis.Analyzer {

    private val extractor = PoseLandmarkExtractor(angle)
    private val detector = PoseDetection.getClient(
        AccuratePoseDetectorOptions.Builder()
            .setDetectorMode(AccuratePoseDetectorOptions.STREAM_MODE)
            .build()
    )

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        val mediaImage = imageProxy.image ?: run { imageProxy.close(); return }
        val rotation = imageProxy.imageInfo.rotationDegrees
        val inputImage = InputImage.fromMediaImage(mediaImage, rotation)

        val imgW = if (rotation == 90 || rotation == 270) imageProxy.height else imageProxy.width
        val imgH = if (rotation == 90 || rotation == 270) imageProxy.width else imageProxy.height

        detector.process(inputImage)
            .addOnSuccessListener { pose ->
                onPoseDetected(extractor.extract(pose, System.currentTimeMillis()), imgW, imgH)
            }
            .addOnCompleteListener { imageProxy.close() }
    }

    fun close() {
        detector.close()
    }
}
