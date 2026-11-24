package it.fexed.newsfeed

import kotlin.math.abs

internal enum class HorizontalSwipeAction {
    NONE,
    ADD_TO_READ,
    REMOVE_FROM_READ,
    NEXT_TOPIC,
    PREVIOUS_TOPIC,
}

internal fun horizontalSwipeAction(
    distancePx: Float,
    elapsedMillis: Long,
    itemUnderFinger: Boolean,
    showingToRead: Boolean,
    topicThresholdPx: Float,
    itemActionThresholdPx: Float,
    quickFlickMaxDurationMillis: Long,
): HorizontalSwipeAction {
    if (abs(distancePx) < topicThresholdPx) return HorizontalSwipeAction.NONE
    if (showingToRead) {
        return if (itemUnderFinger && distancePx > 0 && distancePx >= itemActionThresholdPx) {
            HorizontalSwipeAction.REMOVE_FROM_READ
        } else {
            HorizontalSwipeAction.NONE
        }
    }

    val topicAction = if (distancePx < 0) {
        HorizontalSwipeAction.NEXT_TOPIC
    } else {
        HorizontalSwipeAction.PREVIOUS_TOPIC
    }
    if (!itemUnderFinger || elapsedMillis <= quickFlickMaxDurationMillis || distancePx < 0) {
        return topicAction
    }
    return if (distancePx >= itemActionThresholdPx) {
        HorizontalSwipeAction.ADD_TO_READ
    } else {
        HorizontalSwipeAction.NONE
    }
}
