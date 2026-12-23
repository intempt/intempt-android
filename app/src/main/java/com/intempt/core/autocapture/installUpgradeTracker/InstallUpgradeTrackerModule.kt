package com.intempt.core.autocapture.installUpgradeTracker

import android.content.Context
import dagger.Module
import dagger.Provides
import javax.inject.Singleton

@Module
internal class InstallUpgradeTrackerModule {
    @Provides
    @Singleton
    fun component(
        service: InstallUpgradeTrackerService,
        context: Context,
    ): InstallUpgradeTrackerComponent {
        return InstallUpgradeTrackerComponent(service, reader = PlayMetaInstallReferrerReader(context))
    }
}
