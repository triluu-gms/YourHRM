package vn.yourhrm.people.internal.application.lifecycle;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.people.internal.application.checklist.ChecklistReminders;
import vn.yourhrm.people.internal.application.offboarding.PostSeparationService;

/** The daily steps of the checklist and post-separation streams (BR-PPL-063/076). */
@Configuration(proxyBeanMethods = false)
class LifecycleSteps {

    @Bean
    LifecycleStep checklistReminderStep(ChecklistReminders reminders) {
        return LifecycleStep.of("checklistReminders", 10, reminders::run);
    }

    @Bean
    LifecycleStep obligationReminderStep(PostSeparationService obligations) {
        return LifecycleStep.of("postSeparationReminders", 20, obligations::remindOverdue);
    }
}
