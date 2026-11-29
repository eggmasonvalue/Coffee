package com.github.muellerma.coffee.tiles

import android.service.quicksettings.Tile
import com.github.muellerma.coffee.CoffeeSettings
import com.github.muellerma.coffee.ForegroundService
import com.github.muellerma.coffee.R

class DimmingTile : CoffeeTile() {
    override val action = ForegroundService.ACTION_TOGGLE_DIMMING
    override val tileState: Int
        get() = if (ForegroundService.currentAllowsDimming(this)) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
    override val tileSubtitle: CharSequence
        get() = getString(
            if (ForegroundService.currentAllowsDimming(this)) {
                R.string.tile_dimming_allowed
            } else {
                R.string.tile_dimming_bright
            }
        )

    override fun onClick() {
        if (ForegroundService.isRunning) {
            super.onClick()
        } else {
            performClickHaptic()
            CoffeeSettings.toggleDimming(this)
            updateState()
            updateListeningTiles()
        }
    }
}
