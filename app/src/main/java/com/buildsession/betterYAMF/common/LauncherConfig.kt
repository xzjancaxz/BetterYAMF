package com.buildsession.betterYAMF.common

/**
 * Values adjusted in this session.
 *
 * The system process that stores the config only knows the fields of the build
 * it was started with, so a freshly added setting would be dropped on its way
 * back and the launcher would keep the old value until a reboot. Keeping the
 * last choice here lets it reach the launcher immediately.
 */
object GestureTuning {
    var upPercent: Int? = null
    var sidePercent: Int? = null
}
