package dev.airhand.phone

import android.media.AudioDeviceInfo
import org.junit.Assert.*
import org.junit.Test

/** With Bluetooth earbuds the voice of a call plays at the media volume. */
class EarbudVolumeTest {
    @Test fun onlyBluetoothSoundFollowsTheMediaVolume() {
        for (type in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID)) assertTrue("$type", VoiceRoute.byMedia(type))
        for (type in listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
            assertFalse("$type", VoiceRoute.byMedia(type))
    }

    private fun piece(from: Int, size: Int) = ShortArray(size) { (from + it).toShort() }

    @Test fun aNewTrackGoesOnAtTheSampleWhereTheOldOneStopped() {
        val unplayed = Unplayed()
        // 10 are given each time, and the track is always 25 behind.
        for (n in 0 until 10) unplayed.accepted(piece(n * 10, 10), minOf(25, (n + 1) * 10))
        assertArrayEquals(piece(75, 25), unplayed.last(25))
        assertArrayEquals(piece(93, 7), unplayed.last(7))
        assertEquals(0, unplayed.last(0).size)
    }

    @Test fun whatWasFlushedIsNotPlayedAgain() {
        val unplayed = Unplayed()
        unplayed.accepted(piece(0, 10), 10)
        unplayed.flushed()
        assertEquals(0, unplayed.last(10).size)
        unplayed.accepted(piece(50, 5), 5)
        assertArrayEquals(piece(50, 5), unplayed.last(5))
    }
}
