package com.example.springboot.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import javax.sql.DataSource;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class M3SchemaInitializerConfigurationTest {
    @Test
    void normalizesMySqlSyntaxWithoutChangingStringLiterals() {
        String expression = "(case when (`status` = _utf8mb4'BOOKED') then "
                + "concat(`room_id`,_utf8mb4':',`booking_date`,_utf8mb4':',`time_slot`) else NULL end)";
        String expected = "casewhenstatus='BOOKED'thenconcatroom_id,':',booking_date,':',time_slotelsenullend";
        assertThat(M3SchemaInitializer.normalizeGenerationExpression(expression)).isEqualTo(expected);
        assertThat(M3SchemaInitializer.normalizeGenerationExpression(expression.replace("'", "\\'")))
                .isEqualTo(expected);
        for (String invalidLiteral : new String[]{"'B O O K E D'", "'BOOKED()'", "'booked'"}) {
            assertThat(M3SchemaInitializer.normalizeGenerationExpression(expression.replace("'BOOKED'", invalidLiteral)))
                    .isNotEqualTo(expected);
            assertThat(M3SchemaInitializer.normalizeGenerationExpression(
                    expression.replace("'BOOKED'", invalidLiteral).replace("'", "\\'")))
                    .isNotEqualTo(expected);
        }
        assertThat(M3SchemaInitializer.normalizeGenerationExpression("_utf8mb4'a b(c)''D'"))
                .isEqualTo("'a b(c)''D'");
        String seatExpression = "(case when (`status` in (_utf8mb4'BOOKED',_utf8mb4'CHECKED_IN',_utf8mb4'TEMP_LEAVE')) then "
                + "concat(`room_id`,_utf8mb4':',coalesce(`seat_id`,0),_utf8mb4':',`booking_date`,_utf8mb4':',`time_slot`) else NULL end)";
        assertThat(M3SchemaInitializer.normalizeGenerationExpression(seatExpression))
                .isEqualTo("casewhenstatusin'BOOKED','CHECKED_IN','TEMP_LEAVE'thenconcatroom_id,':',coalesceseat_id,0,':',booking_date,':',time_slotelsenullend");
    }

    @Test
    void enabledByDefaultAndReportsDatabaseFailureDuringStartup() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("Test connection unavailable"));
        new ApplicationContextRunner()
                .withBean(DataSource.class, () -> dataSource)
                .withUserConfiguration(InitializerConfiguration.class)
                .run(context -> assertThat(context.getStartupFailure())
                        .hasStackTraceContaining("M3 database setup failed")
                        .hasStackTraceContaining("Test connection unavailable"));
        verify(dataSource).getConnection();
    }

    @Test
    void canDisableAutomaticDdlWithoutOpeningAConnection() {
        DataSource dataSource = mock(DataSource.class);
        new ApplicationContextRunner()
                .withBean(DataSource.class, () -> dataSource)
                .withUserConfiguration(InitializerConfiguration.class)
                .withPropertyValues("smartcampus.m3.schema.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(M3SchemaInitializer.class);
                });
        verifyNoInteractions(dataSource);
    }

    @Test
    void testResourcesDisableM3DdlWithoutReplacingMainApplicationConfiguration() {
        DataSource dataSource = mock(DataSource.class);
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withBean(DataSource.class, () -> dataSource)
                .withUserConfiguration(InitializerConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(M3SchemaInitializer.class);
                    assertThat(context.getEnvironment().getProperty("smartcampus.m3.schema.enabled"))
                            .isEqualTo("false");
                    assertThat(context.getEnvironment().getProperty("spring.datasource.url"))
                            .startsWith("jdbc:mysql:");
                });
        verifyNoInteractions(dataSource);
    }

    @Configuration(proxyBeanMethods = false)
    @Import(M3SchemaInitializer.class)
    static class InitializerConfiguration {
    }
}
