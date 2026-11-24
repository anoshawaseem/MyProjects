package com.micomm.email.template;

import java.util.UUID;

public class TemplateNotFoundException extends RuntimeException {

    public TemplateNotFoundException(UUID id) {
        super("Template not found: " + id);
    }

    /** For lookups by module template key, e.g. "MEMBERSHIP/WELCOME". */
    public TemplateNotFoundException(String reference) {
        super("Template not found: " + reference);
    }
}
