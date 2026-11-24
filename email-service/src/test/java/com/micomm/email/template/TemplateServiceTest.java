package com.micomm.email.template;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.micomm.email.template.TemplateRequests.ContentRequest;

class TemplateServiceTest {

    @Test
    void eachChannelKeepsOnlyItsOwnFields() {
        List<TemplateRepository.Content> contents = TemplateService.contents(List.of(
                new ContentRequest("email", "Welcome {{memberName}}", "<p>Hi</p>"),
                new ContentRequest("SMS", "  ", "Hi {{memberName}}")));

        assertThat(contents).containsExactly(
                new TemplateRepository.Content("EMAIL", "Welcome {{memberName}}", "<p>Hi</p>"),
                // A blank subject on SMS is treated as none.
                new TemplateRepository.Content("SMS", null, "Hi {{memberName}}"));
    }

    @Test
    void refusesContentThatBreaksAChannelsRules() {
        assertThatThrownBy(() -> TemplateService.contents(List.of(new ContentRequest("EMAIL", null, "<p>x</p>"))))
                .hasMessageContaining("EMAIL content needs a 'subject'");
        assertThatThrownBy(() -> TemplateService.contents(List.of(new ContentRequest("SMS", "Subject", "x"))))
                .hasMessageContaining("SMS content has no subject");
        assertThatThrownBy(() -> TemplateService.contents(List.of(new ContentRequest("SMS", null, "x".repeat(1601)))))
                .hasMessageContaining("1601 characters; the limit is 1600");
        assertThatThrownBy(() -> TemplateService.contents(List.of(new ContentRequest("SMS", null, "a"),
                new ContentRequest("sms", null, "b"))))
                .hasMessageContaining("SMS is repeated");
    }
}
