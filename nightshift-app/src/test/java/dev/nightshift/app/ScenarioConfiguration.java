package dev.nightshift.app;

import dev.nightshift.app.files.InboxLayout;
import java.util.Map;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

@TestConfiguration(proxyBeanMethods = false)
class ScenarioConfiguration {

    @Bean
    Scenario scenario(JdbcTemplate sql, InboxLayout inbox, Map<String, Job> jobs, JobOperator operator) {
        return new Scenario(sql, inbox, jobs, operator);
    }
}
