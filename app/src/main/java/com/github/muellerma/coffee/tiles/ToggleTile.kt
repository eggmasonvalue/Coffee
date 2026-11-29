package com.github.muellerma.coffee.tiles

import com.github.muellerma.coffee.ForegroundService
import com.github.muellerma.coffee.R

class ToggleTile : CoffeeTile() {
    override val action = ForegroundService.ACTION_TOGGLE
    override val tileState: Int
        get() = runningState()
    override val tileSubtitle: CharSequence
        get() = if (ForegroundService.isRunning) {
            formatDuration(ForegroundService.currentDurationMinutes(this))
        } else {
            getString(R.string.tile_state_off)
        }
}
