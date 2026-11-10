package it.fexed.newsfeed

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource

@Composable
internal fun FlavorIcon(modifier: Modifier) {
    Image(
        painter = painterResource(R.mipmap.ic_launcher_chiara),
        contentDescription = null,
        modifier = modifier,
    )
}
