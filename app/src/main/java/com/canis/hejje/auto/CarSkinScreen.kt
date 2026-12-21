package com.canis.hejje.auto

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.versioning.CarAppApiLevels
import androidx.lifecycle.lifecycleScope
import com.canis.hejje.HejjeApp
import com.canis.hejje.R
import kotlinx.coroutines.launch

/** Picks the car map's style; the choice is saved and the map changes at once. */
internal class CarSkinScreen(carContext: CarContext) : Screen(carContext) {
    private val settings = (carContext.applicationContext as HejjeApp).container.settings

    override fun onGetTemplate(): Template {
        val skins = CarSkin.entries
        val current = skins.indexOf(CarSkin.of(settings.current.carSkin)).coerceAtLeast(0)
        val list = ItemList.Builder()
        skins.forEach { list.addItem(Row.Builder().setTitle(carContext.getString(it.label)).build()) }
        list.setSelectedIndex(current)
        list.setOnSelectedListener { i ->
            lifecycleScope.launch {
                settings.update { it.copy(carSkin = skins[i].key) }
                screenManager.pop()
            }
        }
        val title = carContext.getString(R.string.car_style)
        val t = ListTemplate.Builder().setSingleList(list.build())
        if (carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_7) {
            t.setHeader(Header.Builder().setTitle(title).setStartHeaderAction(Action.BACK).build())
        } else {
            @Suppress("DEPRECATION")
            t.setTitle(title).setHeaderAction(Action.BACK)
        }
        return t.build()
    }
}
