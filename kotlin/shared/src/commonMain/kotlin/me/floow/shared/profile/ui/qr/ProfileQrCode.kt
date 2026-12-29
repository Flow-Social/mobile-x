package me.floow.shared.profile.ui.qr

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.alexzhirkevich.qrose.options.QrBallShape
import io.github.alexzhirkevich.qrose.options.QrFrameShape
import io.github.alexzhirkevich.qrose.options.QrPixelShape
import io.github.alexzhirkevich.qrose.options.QrShapes
import io.github.alexzhirkevich.qrose.options.circle
import io.github.alexzhirkevich.qrose.options.roundCorners
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun ProfileQrCode(
    url: String?,
    modifier: Modifier = Modifier,
) {
    if (url.isNullOrBlank()) return
    val painter = rememberQrCodePainter(
        data = url,
        shapes = QrShapes(
            ball = QrBallShape.circle(),
            frame = QrFrameShape.roundCorners(.25f),
            darkPixel = QrPixelShape.roundCorners(),
        ),
    )
    Image(
        painter = painter,
        contentDescription = null,
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White)
            .padding(16.dp),
    )
}

@Preview
@Composable
private fun ProfileQrCodePreview() {
    FlowPreview(darkTheme = false) {
        Box(Modifier.padding(16.dp)) {
            ProfileQrCode(
                url = "https://flow.setka.cyou/profile/demo",
                modifier = Modifier.size(220.dp),
            )
        }
    }
}

@Preview
@Composable
private fun ProfileQrCodeDarkPreview() {
    FlowPreview(darkTheme = true) {
        Box(Modifier.padding(16.dp)) {
            ProfileQrCode(
                url = "https://flow.setka.cyou/profile/demo",
                modifier = Modifier.size(220.dp),
            )
        }
    }
}
