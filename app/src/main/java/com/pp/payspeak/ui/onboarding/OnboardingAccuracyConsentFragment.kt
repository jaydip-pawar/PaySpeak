package com.pp.payspeak.ui.onboarding

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.pp.payspeak.R

/**
 * Play-compliant Prominent Disclosure step for optional anonymized payment pattern sharing.
 *
 * Explicit affirmative consent ("Allow & Continue") or decline ("Not now") is handled by
 * [com.pp.payspeak.ui.OnboardingActivity]'s sticky bottom action bar so users can never
 * accidentally opt in by navigating back or dismissing.
 */
class OnboardingAccuracyConsentFragment : Fragment() {
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_onboarding_accuracy_consent, container, false)
}
