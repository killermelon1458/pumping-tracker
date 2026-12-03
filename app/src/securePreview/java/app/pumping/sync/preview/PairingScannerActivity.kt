package app.pumping.sync.preview

import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.camera.CameraSettings

/** ZXing's capture lifecycle owns permission, preview rotation and result delivery. */
class PairingScannerActivity : CaptureActivity() {
    override fun initializeContent(): DecoratedBarcodeView = super.initializeContent().apply {
        cameraSettings = CameraSettings().apply {
            isAutoFocusEnabled = true
            isContinuousFocusEnabled = true
            isMeteringEnabled = true
        }
        barcodeView.marginFraction = 0.07
    }
}
