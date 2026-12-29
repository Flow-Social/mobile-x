package me.floow.shared.chats.emoji

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Fastfood
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Mood
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.SportsSoccer
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector

@Immutable
data class FlowEmojiCategory(
    val key: String,
    val title: String,
    val icon: ImageVector,
    val emojis: List<String>,
)

object FlowEmojiCatalog {
    val categories: List<FlowEmojiCategory> = listOf(
        FlowEmojiCategory(
            key = "smileys",
            title = "Смайлы",
            icon = me.floow.assetboard.shared.AssetIconsOutlinedMood,
            emojis = listOf(
                "😀","😃","😄","😁","😆","😅","😂","🤣","🥲","🥹","😊","😇","🙂","🙃","😉","😌",
                "😍","🥰","😘","😗","😙","😚","😋","😛","😝","😜","🤪","🤨","🧐","🤓","😎","🥸",
                "🤩","🥳","😏","😒","😞","😔","😟","😕","🙁","☹️","😣","😖","😫","😩","🥺","😢",
                "😭","😮‍💨","😤","😠","😡","🤬","🤯","😳","🥵","🥶","😱","😨","😰","😥","😓","🫣",
                "🤗","🫡","🤔","🫢","🤫","🤥","😶","😶‍🌫️","😐","😑","😬","🫨","🫠","🙄","😯","😦",
                "😧","😮","😲","🥱","😴","🤤","😪","😵","😵‍💫","🫥","🤐","🥴","🤢","🤮","🤧","😷",
                "🤒","🤕","🤑","🤠","😈","👿","👹","👺","🤡","💩","👻","💀","☠️","👽","👾","🤖"
            )
        ),
        FlowEmojiCategory(
            key = "people",
            title = "Жесты и люди",
            icon = me.floow.assetboard.shared.AssetIconsOutlinedFace,
            emojis = listOf(
                "👋","🤚","🖐️","✋","🖖","🫱","🫲","🫳","🫴","👌","🤌","🤏","✌️","🤞","🫰","🤟",
                "🤘","🤙","👈","👉","👆","🖕","👇","☝️","🫵","👍","👎","✊","👊","🤛","🤜","👏",
                "🙌","🫶","👐","🤲","🤝","🙏","✍️","💅","🤳","💪","🦾","🦿","🦵","🦶","👂","🦻",
                "👃","🧠","🫀","🫁","🦷","🦴","👀","👁️","👅","👄","🫦","👶","🧒","👦","👧","🧑",
                "👱","👨","🧔","👩","🧓","👴","👵","🙍","🙎","🙅","🙆","💁","🙋","🧏","🙇","🤦"
            )
        ),
        FlowEmojiCategory(
            key = "nature",
            title = "Природа и животные",
            icon = me.floow.assetboard.shared.AssetIconsOutlinedPets,
            emojis = listOf(
                "🐶","🐱","🐭","🐹","🐰","🦊","🐻","🐼","🐻‍❄️","🐨","🐯","🦁","🐮","🐷","🐽","🐸",
                "🐵","🙈","🙉","🙊","🐒","🐔","🐧","🐦","🐤","🐣","🐥","🦆","🦅","🦉","🦇","🐺",
                "🐗","🐴","🦄","🐝","🪱","🐛","🦋","🐌","🐞","🐜","🪰","🪲","🪳","🦟","🦗","🕷️",
                "🕸️","🦂","🐢","🐍","🦎","🦖","🦕","🐙","🦑","🦐","🦞","🦀","🐡","🐠","🐟","🐬",
                "🐳","🐋","🦈","🦭","🐊","🐅","🐆","🦓","🦍","🦧","🦣","🐘","🦛","🦏","🐪","🐫",
                "🦒","🦘","🦬","🐃","🐂","🐄","🐎","🐖","🐏","🐑","🦙","🐐","🦌","🐕","🐩","🦮"
            )
        ),
        FlowEmojiCategory(
            key = "food",
            title = "Еда и напитки",
            icon = me.floow.assetboard.shared.AssetIconsOutlinedFastfood,
            emojis = listOf(
                "🍏","🍎","🍐","🍊","🍋","🍌","🍉","🍇","🍓","🫐","🍈","🍒","🍑","🥭","🍍","🥥",
                "🥝","🍅","🍆","🥑","🥦","🥬","🥒","🌶️","🫑","🌽","🥕","🫒","🧄","🧅","🥔","🍠",
                "🥐","🥯","🍞","🥖","🥨","🧀","🥚","🍳","🧈","🥞","🧇","🥓","🥩","🍗","🍖","🦴",
                "🌭","🍔","🍟","🍕","🫓","🥪","🥙","🧆","🌮","🌯","🥗","🥘","🫕","🥫","🍝","🍜",
                "🍲","🍛","🍣","🍱","🥟","🦪","🍤","🍙","🍚","🍘","🍥","🥠","🥮","🍢","🍡","🍧",
                "🍨","🍦","🥧","🧁","🍰","🎂","🍮","🍭","🍬","🍫","🍿","🍩","🍪","🌰","🥜","🍯",
                "🥛","🍼","☕️","🍵","🧃","🥤","🧋","🍶","🍺","🍻","🥂","🍷","🥃","🍸","🍹","🍾"
            )
        ),
        FlowEmojiCategory(
            key = "activities",
            title = "Спорт и игры",
            icon = me.floow.assetboard.shared.AssetIconsOutlinedSportsSoccer,
            emojis = listOf(
                "⚽️","🏀","🏈","⚾️","🥎","🎾","🏐","🏉","🥏","🎱","🪀","🏓","🏸","🏒","🏑","🥍",
                "🏏","🪃","🥅","⛳️","🪁","🏹","🎣","🤿","🥊","🥋","🎽","🛹","🛼","🛷","⛸️","🥌",
                "🎿","⛷️","🏂","🪂","🏋️","🤼","🤸","⛹️","🤺","🤾","🏌️","🏇","🧘","🏄","🏊","🤽",
                "🚣","🧗","🚵","🚴","🏆","🥇","🥈","🥉","🏅","🎖️","🏵️","🎗️","🎫","🎟️","🎪","🤹",
                "🎭","🩰","🎨","🎬","🎤","🎧","🎼","🎹","🥁","🪘","🎷","🎺","🪗","🎸","🪕","🎻",
                "🎲","♟️","🎯","🎳","🎮","🎰","🧩"
            )
        ),
        FlowEmojiCategory(
            key = "travel",
            title = "Путешествия",
            icon = me.floow.assetboard.shared.AssetIconsOutlinedDirectionsCar,
            emojis = listOf(
                "🚗","🚕","🚙","🚌","🚎","🏎️","🚓","🚑","🚒","🚐","🛻","🚚","🚛","🚜","🦯","🛴",
                "🚲","🛵","🏍️","🛺","🚨","🚔","🚍","🚘","🚖","🛞","🚡","🚠","🚟","🚃","🚋","🚞",
                "🚝","🚄","🚅","🚈","🚂","🚆","🚇","🚊","🚉","✈️","🛫","🛬","🛩️","💺","🛰️","🚀",
                "🛸","🚁","🛶","⛵️","🚤","🛥️","🛳️","⛴️","🚢","⚓️","🛟","⛽️","🚧","🚦","🚥","🗺️",
                "🗿","🗽","🗼","🏰","🏯","🏟️","🎡","🎢","🛝","🎠","⛲️","⛱️","🏖️","🏝️","🏜️","🌋",
                "⛰️","🏔️","🏕️","⛺️","🛖","🏠","🏡","🏘️","🏚️","🏗️","🏭","🏢","🏬","🏥","🏦","🏨"
            )
        ),
        FlowEmojiCategory(
            key = "objects",
            title = "Предметы",
            icon = me.floow.assetboard.shared.AssetIconsOutlinedLightbulb,
            emojis = listOf(
                "💡","🔦","🏮","🪔","💰","🪙","💵","💶","💷","💸","💳","💎","⚖️","🪜","🧰","🪛",
                "🔧","🔨","⚒️","🛠️","⛏️","🪚","🔩","⚙️","🪤","🧱","⛓️","🧲","🔫","💣","🧨","🪓",
                "🔪","🗡️","⚔️","🛡️","🔮","📿","🧿","💈","⚗️","🔭","🔬","💊","💉","🩸","🩹","🩺",
                "🚪","🪞","🪟","🛏️","🛋️","🪑","🚽","🪠","🚿","🛁","🪒","🧴","🧷","🧹","🧺","🧻",
                "🪣","🧼","🪥","🧽","🧯","🛒","📦","📫","📪","📬","📭","📮","📯","📜","📄","📑"
            )
        ),
        FlowEmojiCategory(
            key = "symbols",
            title = "Символы",
            icon = me.floow.assetboard.shared.AssetIconsOutlinedFavoriteBorder,
            emojis = listOf(
                "❤️","🧡","💛","💚","💙","💜","🖤","🤍","🤎","💔","❤️‍🔥","❤️‍🩹","❣️","💕","💞","💓",
                "💗","💖","💘","💝","💟","☮️","✝️","☪️","🪯","🕉️","☸️","✡️","🔯","🕎","☯️","☦️",
                "🛐","⛎","♈️","♉️","♊️","♋️","♌️","♍️","♎️","♏️","♐️","♑️","♒️","♓️","🆔","⚛️",
                "✅","❌","⭕️","🛑","⛔️","📛","🚫","💯","💢","♨️","❗️","❕","❓","❔","‼️","⁉️",
                "🔆","⚠️","🔱","⚜️","🔰","♻️","🌐","🌀","💤","🏧","🚾","♿️","🅿️","🚹","🚺","🚼",
                "0️⃣","1️⃣","2️⃣","3️⃣","4️⃣","5️⃣","6️⃣","7️⃣","8️⃣","9️⃣","🔟","🔢","#️⃣","*️⃣","▶️","⏸️"
            )
        ),
        FlowEmojiCategory(
            key = "flags",
            title = "Флаги",
            icon = me.floow.assetboard.shared.AssetIconsOutlinedFlag,
            emojis = listOf(
                "🏁","🚩","🎌","🏴","🏳️","🏳️‍🌈","🏳️‍⚧️","🏴‍☠️"
            )
        )
    )
}
