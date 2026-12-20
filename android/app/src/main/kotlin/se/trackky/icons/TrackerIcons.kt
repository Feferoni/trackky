package se.trackky.icons

import androidx.annotation.DrawableRes
import se.trackky.R

/** One allow-listed tracker icon: the stored [key], its bundled vector and the words the picker searches. */
data class TrackerIconInfo(
    val key: String,
    @DrawableRes val drawable: Int,
    val label: String,
    val keywords: String,
)

/**
 * The curated icon allow-list. Only the [TrackerIconInfo.key] is stored (and synced), and every key
 * matches the server's `[a-z0-9_]{1,64}` rule. The vectors are bundled Material Symbols (outlined,
 * Apache-2.0, see android/NOTICE), so the picker works offline.
 */
object TrackerIcons {
    /** Shown for a key that is not in the allow-list, for example one written by a newer app version. */
    @DrawableRes
    val FALLBACK_DRAWABLE: Int = R.drawable.ic_sym_fallback

    val all: List<TrackerIconInfo> =
        listOf(
            TrackerIconInfo("smoking_rooms", R.drawable.ic_sym_smoking_rooms, "Smoking", "cigarette smoke tobacco"),
            TrackerIconInfo("smoke_free", R.drawable.ic_sym_smoke_free, "Smoke free", "no smoking quit"),
            TrackerIconInfo("vaping_rooms", R.drawable.ic_sym_vaping_rooms, "Vaping", "vape"),
            TrackerIconInfo("snus", R.drawable.ic_sym_snus, "Snus", "snus pouch tin dosa nicotine"),
            TrackerIconInfo(
                "snus_free_backslash",
                R.drawable.ic_sym_snus_free_backslash,
                "Nicotine-free snus (slash)",
                "snus pouch tin dosa nicotine nicotine free white zero 0mg",
            ),
            TrackerIconInfo(
                "snus_free_slash",
                R.drawable.ic_sym_snus_free_slash,
                "Nicotine-free snus (slash, other way)",
                "snus pouch tin dosa nicotine nicotine free white zero 0mg",
            ),
            TrackerIconInfo(
                "snus_free_x",
                R.drawable.ic_sym_snus_free_x,
                "Nicotine-free snus (cross)",
                "snus pouch tin dosa nicotine nicotine free white zero 0mg",
            ),
            TrackerIconInfo(
                "snus_free_0mg",
                R.drawable.ic_sym_snus_free_0mg,
                "Nicotine-free snus (0 mg)",
                "snus pouch tin dosa nicotine nicotine free white zero 0mg",
            ),
            TrackerIconInfo("package_2", R.drawable.ic_sym_package_2, "Pouch", "snus nicotine pouch box"),
            TrackerIconInfo("inventory_2", R.drawable.ic_sym_inventory_2, "Box", "package tin snus"),
            TrackerIconInfo("eco", R.drawable.ic_sym_eco, "Leaf", "nicotine free plant herbal"),
            TrackerIconInfo("grass", R.drawable.ic_sym_grass, "Grass", "green herb"),
            TrackerIconInfo("local_fire_department", R.drawable.ic_sym_local_fire_department, "Fire", "flame lighter"),
            TrackerIconInfo("coffee", R.drawable.ic_sym_coffee, "Coffee", "cup mug"),
            TrackerIconInfo("local_cafe", R.drawable.ic_sym_local_cafe, "Cafe", "cup tea"),
            TrackerIconInfo("emoji_food_beverage", R.drawable.ic_sym_emoji_food_beverage, "Tea", "cup hot drink"),
            TrackerIconInfo("water_drop", R.drawable.ic_sym_water_drop, "Water", "drop hydration"),
            TrackerIconInfo("local_drink", R.drawable.ic_sym_local_drink, "Drink", "glass"),
            TrackerIconInfo("water_full", R.drawable.ic_sym_water_full, "Water glass", "hydration"),
            TrackerIconInfo("sports_bar", R.drawable.ic_sym_sports_bar, "Beer", "bar pub"),
            TrackerIconInfo("wine_bar", R.drawable.ic_sym_wine_bar, "Wine", "glass alcohol"),
            TrackerIconInfo("local_bar", R.drawable.ic_sym_local_bar, "Cocktail", "bar alcohol"),
            TrackerIconInfo("liquor", R.drawable.ic_sym_liquor, "Liquor", "spirits alcohol"),
            TrackerIconInfo("nightlife", R.drawable.ic_sym_nightlife, "Nightlife", "party drinks"),
            TrackerIconInfo("restaurant", R.drawable.ic_sym_restaurant, "Meal", "food fork knife"),
            TrackerIconInfo("lunch_dining", R.drawable.ic_sym_lunch_dining, "Lunch", "burger food"),
            TrackerIconInfo("fastfood", R.drawable.ic_sym_fastfood, "Fast food", "burger fries"),
            TrackerIconInfo("bakery_dining", R.drawable.ic_sym_bakery_dining, "Bakery", "bread pastry"),
            TrackerIconInfo("icecream", R.drawable.ic_sym_icecream, "Ice cream", "dessert sweet"),
            TrackerIconInfo("cookie", R.drawable.ic_sym_cookie, "Cookie", "snack sweet"),
            TrackerIconInfo("cake", R.drawable.ic_sym_cake, "Cake", "dessert birthday"),
            TrackerIconInfo("egg_alt", R.drawable.ic_sym_egg_alt, "Egg", "breakfast food"),
            TrackerIconInfo("nutrition", R.drawable.ic_sym_nutrition, "Fruit", "apple healthy"),
            TrackerIconInfo("set_meal", R.drawable.ic_sym_set_meal, "Fish", "dinner food"),
            TrackerIconInfo("ramen_dining", R.drawable.ic_sym_ramen_dining, "Noodles", "soup food"),
            TrackerIconInfo("local_pizza", R.drawable.ic_sym_local_pizza, "Pizza", "food"),
            TrackerIconInfo("medication", R.drawable.ic_sym_medication, "Medication", "pills medicine"),
            TrackerIconInfo("pill", R.drawable.ic_sym_pill, "Pill", "tablet medicine"),
            TrackerIconInfo("vaccines", R.drawable.ic_sym_vaccines, "Injection", "vaccine syringe"),
            TrackerIconInfo("healing", R.drawable.ic_sym_healing, "Bandage", "heal injury"),
            TrackerIconInfo("medical_services", R.drawable.ic_sym_medical_services, "Medical", "doctor health"),
            TrackerIconInfo("fitness_center", R.drawable.ic_sym_fitness_center, "Gym", "workout weights"),
            TrackerIconInfo("directions_run", R.drawable.ic_sym_directions_run, "Run", "running jog"),
            TrackerIconInfo("directions_walk", R.drawable.ic_sym_directions_walk, "Walk", "walking steps"),
            TrackerIconInfo("directions_bike", R.drawable.ic_sym_directions_bike, "Bike", "cycling"),
            TrackerIconInfo("pool", R.drawable.ic_sym_pool, "Swim", "swimming"),
            TrackerIconInfo("self_improvement", R.drawable.ic_sym_self_improvement, "Meditate", "yoga mindfulness"),
            TrackerIconInfo("sports_soccer", R.drawable.ic_sym_sports_soccer, "Football", "soccer sport"),
            TrackerIconInfo("sports_tennis", R.drawable.ic_sym_sports_tennis, "Tennis", "sport"),
            TrackerIconInfo("hiking", R.drawable.ic_sym_hiking, "Hike", "outdoors"),
            TrackerIconInfo("bedtime", R.drawable.ic_sym_bedtime, "Sleep", "night moon"),
            TrackerIconInfo("hotel", R.drawable.ic_sym_hotel, "Bed", "sleep nap"),
            TrackerIconInfo("mood", R.drawable.ic_sym_mood, "Happy", "mood smile"),
            TrackerIconInfo("sentiment_neutral", R.drawable.ic_sym_sentiment_neutral, "Neutral", "mood"),
            TrackerIconInfo("sentiment_dissatisfied", R.drawable.ic_sym_sentiment_dissatisfied, "Sad", "mood"),
            TrackerIconInfo(
                "sentiment_very_dissatisfied",
                R.drawable.ic_sym_sentiment_very_dissatisfied,
                "Angry",
                "mood stress",
            ),
            TrackerIconInfo("psychology", R.drawable.ic_sym_psychology, "Mind", "thoughts therapy"),
            TrackerIconInfo("sick", R.drawable.ic_sym_sick, "Sick", "ill unwell"),
            TrackerIconInfo("monitor_weight", R.drawable.ic_sym_monitor_weight, "Weight", "scale"),
            TrackerIconInfo("favorite", R.drawable.ic_sym_favorite, "Heart", "love favorite"),
            TrackerIconInfo("bolt", R.drawable.ic_sym_bolt, "Energy", "bolt"),
            TrackerIconInfo("work", R.drawable.ic_sym_work, "Work", "job briefcase"),
            TrackerIconInfo("school", R.drawable.ic_sym_school, "Study", "school learn"),
            TrackerIconInfo("menu_book", R.drawable.ic_sym_menu_book, "Read", "book reading"),
            TrackerIconInfo("shower", R.drawable.ic_sym_shower, "Shower", "wash"),
            TrackerIconInfo("brush", R.drawable.ic_sym_brush, "Brush", "teeth brushing"),
            TrackerIconInfo("cleaning_services", R.drawable.ic_sym_cleaning_services, "Cleaning", "chores"),
            TrackerIconInfo("pets", R.drawable.ic_sym_pets, "Pets", "dog cat"),
            TrackerIconInfo("park", R.drawable.ic_sym_park, "Outdoors", "tree nature"),
            TrackerIconInfo("spa", R.drawable.ic_sym_spa, "Spa", "relax"),
            TrackerIconInfo("star", R.drawable.ic_sym_star, "Star", "favorite"),
            TrackerIconInfo("check_circle", R.drawable.ic_sym_check_circle, "Done", "check"),
            TrackerIconInfo("phone_android", R.drawable.ic_sym_phone_android, "Phone", "screen time"),
            TrackerIconInfo("tv", R.drawable.ic_sym_tv, "TV", "screen time"),
            TrackerIconInfo("sports_esports", R.drawable.ic_sym_sports_esports, "Gaming", "games"),
        )

    private val byKey: Map<String, TrackerIconInfo> = all.associateBy { it.key }

    private val keyPattern = Regex("[a-z0-9_]{1,64}")

    /** True when [key] is a well-formed icon id (the server's rule) that is also in the allow-list. */
    fun isAllowed(key: String): Boolean = keyPattern.matches(key) && key in byKey

    fun find(key: String): TrackerIconInfo? = byKey[key]

    /** Drawable for [key], or [FALLBACK_DRAWABLE] when the key is unknown. */
    @DrawableRes
    fun drawableFor(key: String): Int = byKey[key]?.drawable ?: FALLBACK_DRAWABLE

    /**
     * Icons matching every whitespace-separated word of [query] in the key, label or keywords
     * (case-insensitive). A blank query returns the whole list.
     */
    fun search(query: String): List<TrackerIconInfo> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return all
        return all.filter { icon ->
            val haystack = "${icon.key} ${icon.label} ${icon.keywords}".lowercase()
            words.all { it in haystack }
        }
    }
}
