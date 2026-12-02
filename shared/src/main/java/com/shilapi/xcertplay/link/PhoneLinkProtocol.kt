package com.shilapi.xcertplay.link

/**
 * Every phone-to-head-unit link DiPlay offers, and the two it cannot.
 *
 * This exists because "support HiCar / ICCOA Carlink" sounds like two equal work items and is not: the
 * car side is licensed, not published, so neither can be built by a third party at all. Writing that
 * down next to the one that *can* be built is the difference between a roadmap and a wish list.
 *
 * The table used to carry the ADB mirror as well. That implementation was removed once the merged
 * DiAuto receiver covered Android Auto end to end; `docs/PHONE_LINK_PROTOCOLS.md` records what it did
 * and which commits to look at if it is ever wanted back. CarLife is the other half of that removal
 * and is back in the table, because the six-channel head unit code exists in this tree again — it
 * still has no screen, which is exactly what [exposed] is for.
 *
 * Three separate questions, answered separately: [available] is whether anything outside the repo
 * stands in the way, [wired] is whether the code exists in this tree, and [exposed] is whether the
 * driver can actually reach it.
 */
enum class PhoneLinkProtocol(
    /** What the settings screen shows. */
    val label: String,

    /** True when nothing external — licence, SDK, certification — stops DiPlay from speaking it. */
    val available: Boolean,

    /** True when this tree contains a working implementation, not just a plan. */
    val wired: Boolean,

    /** True when the driver can start it from the app. Implies [wired]. */
    val exposed: Boolean,

    /** Why not, when [available] is false. Shown in the UI instead of a dead button. */
    val blockedReason: String?,

    /** Why an implemented link has no entry point yet. Non-null exactly when [wired] and not [exposed]. */
    val hiddenReason: String? = null,
) {
    /**
     * Apple's protocol, and the one DiPlay already speaks end to end.
     *
     * The phone side is iOS itself, so nothing is installed and nothing is asked of the driver beyond
     * plugging the cable in.
     */
    CARPLAY(
        "CarPlay",
        available = true,
        wired = true,
        exposed = true,
        blockedReason = null,
    ),

    /**
     * Android Auto projection, served by the merged DiAuto receiver (`:autoreceiver`).
     *
     * The protocol is not Google's private property — AAP is a protocol, and only the *head unit
     * certificate* is gated: Google's own client accepts nothing but a Google-issued one. Swapping the
     * phone side for AARE removes that gate, which is why this is offered here.
     *
     * Worth being precise about, because it decides who can use it: AARE is an ordinary APK and needs
     * no Play Services and no root, so any Android phone that can install an APK can be a sender —
     * including domestic ROMs with no GMS. What it cannot cover is HarmonyOS NEXT, which does not run
     * APKs at all. It is also the reason the zero-install ADB mirror was dropped: one implementation
     * of the protocol instead of two half-maintained ones.
     */
    ANDROID_AUTO(
        "Android Auto（AAP）",
        available = true,
        wired = true,
        exposed = true,
        blockedReason = null,
    ),

    /**
     * Baidu CarLife.
     *
     * The head-unit half is published by Baidu under Apache-2.0 (`CarLife-Vehicle-Lib` and
     * `CarLife-Android-Vehicle` in `ApolloAuto/apollo-DuerOS`), including the `.proto` files, the six
     * channel ports and the `adb forward` wiring, so this one is implemented in
     * `com.shilapi.xcertplay.carlife` rather than merely planned.
     *
     * Served by [com.shilapi.xcertplay.carlife.CarLifeActivity] over ADB (USB or TCP). The driver can
     * launch it from the settings screen or via ADB.
     *
     * The phone needs Baidu's CarLife app, which is a normal install from domestic app stores.
     */
    CARLIFE(
        "百度 CarLife",
        available = true,
        wired = true,
        exposed = true,
        blockedReason = null,
        hiddenReason = null,
    ),

    /**
     * Samsung CarLink (One UI China ROM built-in `com.samsung.android.carlink` / `com.baidu.carlife.samsung`).
     *
     * Uses the CarLife 6-channel transport with Samsung-specific device/feature negotiation and works
     * both natively on the head unit and through Browser Cast over LAN.
     */
    SAMSUNG_CARLINK(
        "三星车联",
        available = true,
        wired = true,
        exposed = true,
        blockedReason = null,
        hiddenReason = null,
    ),

    /**
     * Huawei HiCar.
     *
     * Blocked, and not for lack of skill: Huawei does not publish the device SDK at all. Their own
     * developer site states the SDKs and tools "have not been publicly released" and that integration
     * requires the partnership process — application, access approval, signed usage agreement, then
     * certification before production. The one public exception is FAW getting the *source* under a
     * bilateral agreement, which is not a path a third-party head unit can take.
     */
    HICAR(
        "华为 HiCar",
        available = false,
        wired = false,
        exposed = false,
        blockedReason = "华为未公开 HiCar 车机端 SDK，需签合作与准入协议后才能集成",
    ),

    /**
     * ICCOA Carlink (the OPPO/vivo/Xiaomi alliance standard).
     *
     * Blocked for the same class of reason, plus a hard gate on the phone side: the alliance states that
     * a head unit must pass Carlink certification before OPPO/vivo/Xiaomi phones will recognise it. An
     * unlicensed implementation is not "unsupported", it is invisible — the phone never offers the
     * connection, so there is nothing to debug.
     */
    ICCOA_CARLINK(
        "ICCOA Carlink",
        available = false,
        wired = false,
        exposed = false,
        blockedReason = "需 ICCOA 联盟 SDK 并通过认证，否则手机端不识别未认证车机",
    ),
    ;

    init {
        // Three invariants that keep the table from drifting: nothing reaches the driver without an
        // implementation behind it, nothing is implemented for a protocol we cannot legally speak, and
        // every link the driver cannot reach explains itself.
        require(!exposed || wired) { "$name: exposed implies wired" }
        require(!wired || available) { "$name: wired implies available" }
        require((wired && !exposed) == (hiddenReason != null)) {
            "$name: hiddenReason must be set exactly when the link is wired but not exposed"
        }
        require(exposed || blockedReason != null || hiddenReason != null) {
            "$name: a link the driver cannot reach needs a reason"
        }
    }

    companion object {
        /** What the settings screen can offer today — i.e. what the driver can actually start. */
        fun offered(): List<PhoneLinkProtocol> = entries.filter { it.exposed }

        /** Built and tested, but with no entry point yet. Do not present these as selectable. */
        fun wiredButHidden(): List<PhoneLinkProtocol> = entries.filter { it.wired && !it.exposed }

        /** Everything blocked on a licence, with the reason, so the UI can explain rather than omit. */
        fun blocked(): List<PhoneLinkProtocol> = entries.filter { !it.available }

        fun fromName(name: String?): PhoneLinkProtocol? = entries.firstOrNull { it.name == name }
    }
}
