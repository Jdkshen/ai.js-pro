package com.jdkshen.aijspro.vd

/**
 * Launch-token gate for [VdPipActivity].
 *
 * The activity is not exported (see AndroidManifest.xml) and must additionally only
 * accept an Intent carrying the token of the outstanding [VdPipActivity.open] request.
 * That keeps direct `am start` / stale-intent starts from creating a display or
 * attaching a surface to the running slot-1 display even if the component becomes
 * reachable again by mistake.
 */
internal object VdPreviewLaunchPolicy {
    fun accepts(hasRequestExtra: Boolean, providedToken: String?, expectedToken: String?): Boolean =
        hasRequestExtra && !expectedToken.isNullOrEmpty() && providedToken == expectedToken
}
