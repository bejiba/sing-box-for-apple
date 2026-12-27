package com.zsheep.box.ui.navigation

object AppRoutes {
    const val DASHBOARD = "dashboard"
    const val GROUPS = "groups"
    const val SETTINGS = "settings"

    const val CONNECTIONS = "connections"
    const val CONNECTION_DETAILS = "connection_details/{connectionId}"
    const val DNS_CACHE = "dns_cache"

    const val SUBNET_LIST = "subnet_list/{profileId}"
    const val SUBNET_EDITOR = "subnet_editor/{profileId}/{groupTag}"

    const val PROFILES = "profiles"
    const val NEW_PROFILE = "new_profile"
    const val EDIT_PROFILE = "edit_profile/{profileId}"
    const val EDIT_PROFILE_CONTENT = "edit_profile_content/{profileId}"
    const val VISUAL_EDITOR = "visual_editor/{profileId}"
    const val VISUAL_PROXIES = "visual_proxies/{profileId}"
    const val VISUAL_GROUPS = "visual_groups/{profileId}"
    const val VISUAL_RULES = "visual_rules/{profileId}"
    const val VISUAL_RULE_SETS = "visual_rule_sets/{profileId}"

    const val MITM_CERT = "mitm_cert/{profileId}"
    const val MITM_HOSTNAMES = "mitm_hostnames/{profileId}"
    const val REWRITE_RULES = "rewrite_rules/{profileId}"
    const val REWRITE_HISTORY = "rewrite_history/{profileId}"
    const val MODULES_LIST = "modules_list/{profileId}"

    const val VPN_SETTINGS = "vpn_settings"
    const val PER_APP_PROXY = "per_app_proxy"
    const val HOTSPOT_SHARE = "hotspot_share"
    const val GENERAL_SETTINGS = "general_settings"
    const val LOGS = "logs"
    const val SERVICE_LOG = "service_log"
    const val PROFILE_RELOAD = "profile_reload"
    const val PROFILE_OVERRIDE = "profile_override"
    const val EXTERNAL_CONTROLLER = "external_controller"
    const val CORE_INFO = "core_info"

    fun connectionDetails(id: String): String = "connection_details/${android.net.Uri.encode(id)}"
    fun subnetList(profileId: Long): String = "subnet_list/$profileId"
    fun subnetEditor(profileId: Long, groupTag: String = ""): String =
        "subnet_editor/$profileId/${android.net.Uri.encode(groupTag.ifEmpty { "__new__" })}"
    fun editProfile(profileId: Long): String = "edit_profile/$profileId"
    fun editProfileContent(profileId: Long): String = "edit_profile_content/$profileId"
    fun visualEditor(profileId: Long): String = "visual_editor/$profileId"
    fun visualProxies(profileId: Long): String = "visual_proxies/$profileId"
    fun visualGroups(profileId: Long): String = "visual_groups/$profileId"
    fun visualRules(profileId: Long): String = "visual_rules/$profileId"
    fun visualRuleSets(profileId: Long): String = "visual_rule_sets/$profileId"
    fun mitmCert(profileId: Long): String = "mitm_cert/$profileId"
    fun mitmHostnames(profileId: Long): String = "mitm_hostnames/$profileId"
    fun rewriteRules(profileId: Long): String = "rewrite_rules/$profileId"
    fun rewriteHistory(profileId: Long): String = "rewrite_history/$profileId"
    fun modulesList(profileId: Long): String = "modules_list/$profileId"
}
