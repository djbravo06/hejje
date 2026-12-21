package com.canis.hejje.auto

import androidx.annotation.StringRes
import com.canis.hejje.R
import com.canis.hejje.ui.map.MapStyle

/**
 * The car map's looks. Every skin is the app's own style over the free OpenFreeMap tiles (OpenMapTiles
 * schema, data © OpenStreetMap contributors), with a day and a night version: the car decides which
 * (its light sensor or clock), as Android Auto requires of maps.
 */
internal enum class CarSkin(val key: String, @StringRes val label: Int, private val day: SkinColors, private val night: SkinColors) {
    HEJJE("auto", R.string.car_skin_hejje, SkinColors(
        dark = false, background = "#F1EEEA", water = "#C9D7E1", green = "#DFE6D6", building = "#E5E0DA", buildingTop = "#DCD6CF",
        roadMinor = "#FFFFFF", roadMajor = "#FFFFFF", motorway = "#F3D9B5", casing = "#D9D2CA", rail = "#D3CEC8",
        label = "#4F4A45", labelMinor = "#7D7771", halo = "#F7F5F2", route = "#E8772E", routeCasing = "#FFFFFF", place = "#E8772E",
    ), SkinColors(
        dark = true, background = "#15181B", water = "#0E1318", green = "#192019", building = "#1E2226", buildingTop = "#262B30",
        roadMinor = "#30363C", roadMajor = "#46505A", motorway = "#5E523F", casing = null, rail = "#2A2E32",
        label = "#C9C4BE", labelMinor = "#8E8984", halo = "#15181B", route = "#FF8A3D", routeCasing = "#15181B", place = "#FF8A3D",
    )),
    NEON("neon", R.string.car_skin_neon, SkinColors(
        dark = false, background = "#F3F0FF", water = "#D6E2FF", green = "#E9E6F8", building = "#E6E1F5", buildingTop = "#D9D1F0",
        roadMinor = "#FFFFFF", roadMajor = "#E0559F", motorway = "#17AFBB", casing = "#CFC6EA", rail = "#D6CFEA",
        label = "#2B2350", labelMinor = "#6A6196", halo = "#F8F6FF", route = "#EF8A00", routeCasing = "#FFFFFF", place = "#EF8A00", glow = false,
    ), SkinColors(
        dark = true, background = "#120F26", water = "#0B1634", green = "#16152E", building = "#1C1838", buildingTop = "#2A2352",
        roadMinor = "#2B2552", roadMajor = "#D2449A", motorway = "#36D6E0", casing = null, rail = "#2A2448",
        label = "#E4DEFF", labelMinor = "#A79FD6", halo = "#120F26", route = "#FFB347", routeCasing = "#120F26", place = "#FFB347", glow = true,
    )),
    ATLAS("atlas", R.string.car_skin_atlas, SkinColors(
        dark = false, background = "#F4EBD9", water = "#9CC6DE", green = "#CDDDB0", building = "#E7DAC4", buildingTop = "#DCCCB2",
        roadMinor = "#FFFFFF", roadMajor = "#F4C04E", motorway = "#5B8FD1", casing = "#B9A88C", rail = "#BDB09A",
        label = "#3B3227", labelMinor = "#6B5F50", halo = "#FBF5EA", route = "#E8592E", routeCasing = "#FFFFFF", place = "#C2412A",
    ), SkinColors(
        dark = true, background = "#1E1A14", water = "#1B2B38", green = "#222A1C", building = "#2A2520", buildingTop = "#352F28",
        roadMinor = "#3A342B", roadMajor = "#B8892F", motorway = "#4F7DB8", casing = null, rail = "#3A342C",
        label = "#EDE2CC", labelMinor = "#A89A82", halo = "#1E1A14", route = "#FF7A45", routeCasing = "#1E1A14", place = "#FF7A45",
    )),
    SUNSET("sunset", R.string.car_skin_sunset, SkinColors(
        dark = false, background = "#FBEDE4", water = "#CFE3EA", green = "#EEE4D6", building = "#F2DED3", buildingTop = "#E8CFC1",
        roadMinor = "#FFFFFF", roadMajor = "#E9967A", motorway = "#EDBE5F", casing = "#E2C3B4", rail = "#E0CABD",
        label = "#4A2C3A", labelMinor = "#866272", halo = "#FFF6F0", route = "#1FA595", routeCasing = "#FFFFFF", place = "#1FA595",
    ), SkinColors(
        dark = true, background = "#2A1A2D", water = "#1D2040", green = "#2D2131", building = "#382536", buildingTop = "#4A2F45",
        roadMinor = "#4B3047", roadMajor = "#E07A5F", motorway = "#F2CC8F", casing = null, rail = "#45303F",
        label = "#F6E1CF", labelMinor = "#C4A59A", halo = "#2A1A2D", route = "#5ED3C6", routeCasing = "#2A1A2D", place = "#5ED3C6",
    )),
    ARCTIC("arctic", R.string.car_skin_arctic, SkinColors(
        dark = false, background = "#EEF3F7", water = "#BCD4E6", green = "#DCE8E3", building = "#E0E7EE", buildingTop = "#D3DCE5",
        roadMinor = "#FFFFFF", roadMajor = "#FFFFFF", motorway = "#A7C1DA", casing = "#C6D3DE", rail = "#C9D3DC",
        label = "#3F4F5D", labelMinor = "#6C7C8A", halo = "#F5F8FB", route = "#E8772E", routeCasing = "#FFFFFF", place = "#D05A1E",
    ), SkinColors(
        dark = true, background = "#0F1A24", water = "#13283A", green = "#142226", building = "#18242F", buildingTop = "#213140",
        roadMinor = "#22313F", roadMajor = "#3C5A75", motorway = "#6F9CC4", casing = null, rail = "#1E2B37",
        label = "#D5E3EF", labelMinor = "#8AA0B3", halo = "#0F1A24", route = "#FF8A3D", routeCasing = "#0F1A24", place = "#FF9A57",
    )),
    TERRAIN("terrain", R.string.car_skin_terrain, SkinColors(
        dark = false, background = "#EEEADF", water = "#B3CFE0", green = "#D0E0BE", building = "#E2DCD1", buildingTop = "#D6CFC2",
        roadMinor = "#FFFFFF", roadMajor = "#FFF6DC", motorway = "#E5C26A", casing = "#CFC2A8", rail = "#CBC2B3",
        label = "#4A453E", labelMinor = "#7A7368", halo = "#F6F3EC", route = "#E8772E", routeCasing = "#FFFFFF", place = "#B5481F", hills = true,
    ), SkinColors(
        dark = true, background = "#1A1C18", water = "#14232E", green = "#1E2719", building = "#24261F", buildingTop = "#2E3027",
        roadMinor = "#34352D", roadMajor = "#5A5641", motorway = "#A88B42", casing = null, rail = "#2E2F28",
        label = "#E3DED1", labelMinor = "#9B9585", halo = "#1A1C18", route = "#FF8A3D", routeCasing = "#1A1C18", place = "#F08A4A", hills = true,
    )),
    ;

    /** The colours drawn: day or night, as the car says. */
    fun colors(carDark: Boolean): SkinColors = if (carDark) night else day

    companion object {
        /** Unknown or retired keys (Hejje day and night, Radar, Blueprint) become [HEJJE]. */
        fun of(key: String?): CarSkin = entries.firstOrNull { it.key == key } ?: HEJJE
    }
}

/** One skin's colours (#RRGGBB). [casing] outlines roads on light skins; [glow] haloes the main roads; [hills] shades the terrain. */
internal class SkinColors(
    val dark: Boolean,
    val background: String, val water: String, val green: String, val building: String, val buildingTop: String,
    val roadMinor: String, val roadMajor: String, val motorway: String, val casing: String?, val rail: String,
    val label: String, val labelMinor: String, val halo: String,
    val route: String, val routeCasing: String, val place: String,
    val glow: Boolean = false, val hills: Boolean = false,
) {
    /** The old trip being followed: the place colour, which differs from the drive line on every skin. */
    val guide: String get() = if (dark) "#7FB6FF" else "#2F6FD6"
}

/**
 * The car map's style JSON. Names are kept few and large: main road names from zoom 14, other
 * streets from 16, areas and towns at their zooms. Two nearly invisible layers let the map be
 * asked which road and area the car is on ([ROAD_QUERY], [AREA_QUERY]); the drive's route and the
 * user's places are GeoJSON sources filled in by [CarMap].
 */
internal object CarMapStyle {
    const val ROUTE = "route"
    const val GUIDE = "guide-route"
    /** How strongly roads show through raised buildings. */
    private const val XRAY = 0.35
    const val PLACES = "places"
    const val ROAD_QUERY = "road-query"
    const val AREA_QUERY = "area-query"
    const val PLACE_NAME = "place-name"
    /** Free elevation tiles (Terrarium encoding), the same the replay uses. */
    private const val DEM = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"
    private const val EMPTY = """{"type":"FeatureCollection","features":[]}"""
    private const val NAME = """["coalesce",["get","name:latin"],["get","name"]]"""

    fun json(c: SkinColors, buildings3d: Boolean): String {
        val layers = ArrayList<String>()
        fun w(vararg stops: Pair<Int, Double>) =
            """["interpolate",["exponential",1.5],["zoom"],${stops.joinToString(",") { "${it.first},${it.second}" }}]"""
        fun fill(id: String, layer: String, color: String, filter: String? = null, minzoom: Int = 0, opacity: Double = 1.0) {
            layers += """{"id":"$id","type":"fill","source":"ofm","source-layer":"$layer","minzoom":$minzoom""" +
                (filter?.let { ""","filter":$it""" } ?: "") + ""","paint":{"fill-color":"$color","fill-opacity":$opacity}}"""
        }
        fun line(id: String, layer: String, color: String, filter: String, width: String, minzoom: Int = 0, dash: String? = null, blur: Double = 0.0, opacity: Double = 1.0) {
            layers += """{"id":"$id","type":"line","source":"ofm","source-layer":"$layer","minzoom":$minzoom,"filter":$filter,""" +
                """"layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"$color","line-width":$width,"line-opacity":$opacity""" +
                (if (blur > 0) ""","line-blur":$blur""" else "") + (dash?.let { ""","line-dasharray":$it""" } ?: "") + "}}"
        }
        fun label(id: String, layer: String, filter: String, size: String, color: String, minzoom: Number, maxzoom: Number = 24, line: Boolean = false, bold: Boolean = false) {
            layers += """{"id":"$id","type":"symbol","source":"ofm","source-layer":"$layer","minzoom":$minzoom,"maxzoom":$maxzoom,"filter":$filter,""" +
                """"layout":{"text-field":$NAME,"text-font":["${if (bold) MapStyle.FONT_BOLD else MapStyle.FONT}"],"text-size":$size,""" +
                (if (line) """"symbol-placement":"line","text-padding":40,""" else """"text-padding":8,""") + """"text-max-width":9},""" +
                """"paint":{"text-color":"$color","text-halo-color":"${c.halo}","text-halo-width":1.8}}"""
        }
        val minor = """["in",["get","class"],["literal",["minor","service"]]]"""
        val major = """["in",["get","class"],["literal",["primary","secondary","tertiary","trunk"]]]"""
        val motorway = """["==",["get","class"],"motorway"]"""
        val minorW = w(12 to 0.6, 14 to 2.5, 18 to 14.0)
        val majorW = w(7 to 0.6, 12 to 2.5, 14 to 5.0, 18 to 22.0)
        val motorwayW = w(5 to 0.8, 12 to 3.0, 14 to 6.0, 18 to 24.0)

        layers += """{"id":"background","type":"background","paint":{"background-color":"${c.background}"}}"""
        if (c.hills) {
            val (shadow, highlight, accent) = if (c.dark) Triple("#000000", "#3A3B33", "#2A281F") else Triple("#5A4E3C", "#FFFFFF", "#8A7B62")
            layers += """{"id":"hills","type":"hillshade","source":"dem","paint":{"hillshade-exaggeration":0.45,""" +
                """"hillshade-shadow-color":"$shadow","hillshade-highlight-color":"$highlight","hillshade-accent-color":"$accent"}}"""
        }
        fill("landcover", "landcover", c.green, """["in",["get","class"],["literal",["wood","grass","farmland"]]]""", opacity = 0.6)
        fill("park", "park", c.green)
        fill("water", "water", c.water)
        line("waterway", "waterway", c.water, """["==",["geometry-type"],"LineString"]""", w(8 to 0.5, 14 to 2.0), minzoom = 8)
        if (!buildings3d) fill("building", "building", c.building, minzoom = 15)
        line("rail", "transportation", c.rail, """["==",["get","class"],"rail"]""", w(10 to 0.5, 16 to 1.5), minzoom = 10, dash = "[3,3]")
        c.casing?.let { casing ->
            line("road-minor-casing", "transportation", casing, minor, w(12 to 1.0, 14 to 3.5, 18 to 16.0), minzoom = 13)
            line("road-major-casing", "transportation", casing, major, w(7 to 1.0, 12 to 3.5, 14 to 6.5, 18 to 24.0), minzoom = 9)
            line("motorway-casing", "transportation", casing, motorway, w(5 to 1.2, 12 to 4.0, 14 to 7.5, 18 to 26.0), minzoom = 7)
        }
        if (c.glow) {
            line("road-major-glow", "transportation", c.roadMajor, major, w(7 to 2.0, 12 to 6.0, 14 to 10.0, 18 to 34.0), minzoom = 9, blur = 6.0, opacity = 0.35)
            line("motorway-glow", "transportation", c.motorway, motorway, w(5 to 2.0, 12 to 7.0, 14 to 12.0, 18 to 36.0), minzoom = 6, blur = 6.0, opacity = 0.4)
        }
        line("road-minor", "transportation", c.roadMinor, minor, minorW, minzoom = 12)
        line("road-major", "transportation", c.roadMajor, major, majorW, minzoom = 7)
        line("motorway", "transportation", c.motorway, motorway, motorwayW, minzoom = 5)
        // Asked which road the car is on: drawn so faintly it can't be seen.
        line(ROAD_QUERY, "transportation_name", c.background, """["has","name"]""", w(10 to 6.0, 18 to 30.0), minzoom = 10, opacity = 0.01)
        layers += """{"id":"$AREA_QUERY","type":"circle","source":"ofm","source-layer":"place",""" +
            """"filter":["in",["get","class"],["literal",["suburb","neighbourhood","quarter","village","hamlet","town","city"]]],""" +
            """"paint":{"circle-radius":2,"circle-color":"${c.background}","circle-opacity":0.01}}"""

        // The old trip being followed, under the drive so far.
        val routeW = w(10 to 4.0, 14 to 7.0, 16 to 10.0, 18 to 15.0)
        val guideW = w(10 to 7.0, 14 to 12.0, 16 to 17.0, 18 to 24.0)
        layers += """{"id":"guide","type":"line","source":"$GUIDE","layout":{"line-cap":"round","line-join":"round"},""" +
            """"paint":{"line-color":"${c.guide}","line-width":$guideW,"line-opacity":0.5}}"""
        // The drive so far, over the roads.
        layers += """{"id":"route-casing","type":"line","source":"$ROUTE","layout":{"line-cap":"round","line-join":"round"},""" +
            """"paint":{"line-color":"${c.routeCasing}","line-width":${w(10 to 6.5, 14 to 11.0, 16 to 15.0, 18 to 21.0)}}}"""
        layers += """{"id":"route","type":"line","source":"$ROUTE","layout":{"line-cap":"round","line-join":"round"},""" +
            """"paint":{"line-color":"${c.route}","line-width":$routeW}}"""
        if (buildings3d) {
            // Raised buildings over the roads, and the roads (and drive) faintly through them, so a
            // road behind a building still shows where it goes.
            layers += """{"id":"building","type":"fill-extrusion","source":"ofm","source-layer":"building","minzoom":15,""" +
                """"paint":{"fill-extrusion-color":"${c.buildingTop}","fill-extrusion-opacity":0.7,""" +
                """"fill-extrusion-height":["coalesce",["get","render_height"],8],"fill-extrusion-base":["coalesce",["get","render_min_height"],0]}}"""
            line("road-major-xray", "transportation", c.roadMajor, major, majorW, minzoom = 15, opacity = XRAY)
            line("motorway-xray", "transportation", c.motorway, motorway, motorwayW, minzoom = 15, opacity = XRAY)
            layers += """{"id":"guide-xray","type":"line","source":"$GUIDE","minzoom":15,"layout":{"line-cap":"round","line-join":"round"},""" +
                """"paint":{"line-color":"${c.guide}","line-width":$guideW,"line-opacity":${XRAY * 0.8}}}"""
            layers += """{"id":"route-xray","type":"line","source":"$ROUTE","minzoom":15,"layout":{"line-cap":"round","line-join":"round"},""" +
                """"paint":{"line-color":"${c.route}","line-width":$routeW,"line-opacity":${XRAY + 0.1}}}"""
        }

        // Few names, large: main roads from zoom 14, side streets only when close in.
        label("road-name-minor", "transportation_name", """["in",["get","class"],["literal",["tertiary","minor"]]]""", "14", c.labelMinor, minzoom = 16.5, line = true)
        label("road-name", "transportation_name", """["in",["get","class"],["literal",["primary","secondary","trunk","motorway"]]]""",
            w(14 to 14.0, 18 to 18.0), c.label, minzoom = 14, line = true, bold = true)
        label("area-name", "place", """["in",["get","class"],["literal",["suburb","quarter","village"]]]""", "15", c.labelMinor, minzoom = 12, maxzoom = 16.5)
        label("town-name", "place", """["==",["get","class"],"town"]""", "16", c.label, minzoom = 9, maxzoom = 15, bold = true)
        label("city-name", "place", """["==",["get","class"],"city"]""", "18", c.label, minzoom = 4, maxzoom = 13, bold = true)

        // The user's places, always shown with their full names.
        layers += """{"id":"place-dot","type":"circle","source":"$PLACES","paint":{"circle-radius":8,"circle-color":"${c.place}",""" +
            """"circle-stroke-color":"${c.halo}","circle-stroke-width":2.5}}"""
        layers += """{"id":"$PLACE_NAME","type":"symbol","source":"$PLACES","layout":{"text-field":["get","name"],"text-font":["${MapStyle.FONT_BOLD}"],""" +
            """"text-size":17,"text-max-width":16,"text-anchor":"top","text-offset":[0,0.9],"text-allow-overlap":true,"text-ignore-placement":true},""" +
            """"paint":{"text-color":"${c.label}","text-halo-color":"${c.halo}","text-halo-width":2}}"""

        val dem = if (c.hills) ""","dem":{"type":"raster-dem","tiles":["$DEM"],"tileSize":256,"encoding":"terrarium","maxzoom":14}""" else ""
        val sources = """"ofm":{"type":"vector","url":"${MapStyle.TILES}","attribution":"${MapStyle.ATTRIBUTION}"},""" +
            """"$ROUTE":{"type":"geojson","data":$EMPTY},"$GUIDE":{"type":"geojson","data":$EMPTY},"$PLACES":{"type":"geojson","data":$EMPTY}$dem"""
        return """{"version":8,"name":"Hejje car","glyphs":"${MapStyle.GLYPHS}","sources":{$sources},"layers":[${layers.joinToString(",")}]}"""
    }
}
