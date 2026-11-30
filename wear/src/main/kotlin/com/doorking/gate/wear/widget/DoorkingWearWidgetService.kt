package com.doorking.gate.wear.widget

import androidx.glance.wear.AssociateWithGlanceWearWidget
import androidx.glance.wear.GlanceWearWidget
import androidx.glance.wear.GlanceWearWidgetService

@AssociateWithGlanceWearWidget(DoorkingWearWidget::class)
class DoorkingWearWidgetService : GlanceWearWidgetService() {
    override val widget: GlanceWearWidget = DoorkingWearWidget()
}
