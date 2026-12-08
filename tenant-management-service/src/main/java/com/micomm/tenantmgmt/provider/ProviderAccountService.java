package com.micomm.tenantmgmt.provider;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.micomm.tenantmgmt.provider.EventWebhookKeys.InvalidEventWebhookKeyException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class ProviderAccountService {

    private static final String SENDGRID = "SENDGRID";

    private final ProviderAccountRepository providerAccountRepository;
    private final ProviderTypeRepository providerTypeRepository;
    private final ObjectMapper objectMapper;

    public ProviderAccountService(ProviderAccountRepository providerAccountRepository,
            ProviderTypeRepository providerTypeRepository, ObjectMapper objectMapper) {
        this.providerAccountRepository = providerAccountRepository;
        this.providerTypeRepository = providerTypeRepository;
        this.objectMapper = objectMapper;
    }

    public List<ProviderAccount> listForClub(UUID clubId) {
        return providerAccountRepository.findByClubId(clubId);
    }

    public ProviderAccount create(UUID clubId, UUID providerTypeId, String name, String secretReference, String configJson) {
        ProviderAccount account = new ProviderAccount();
        account.setClubId(clubId);
        account.setProviderTypeId(providerTypeId);
        account.setName(name);
        account.setSecretReference(secretReference);
        account.setConfigJson(configJson);
        account.setStatus("ACTIVE");
        return providerAccountRepository.save(account);
    }

    public void delete(UUID id) {
        ProviderAccount account = providerAccountRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Provider account not found: " + id));
        account.setStatus("DISABLED");
        providerAccountRepository.save(account);
    }

    /**
     * Sets (or, with a blank key, removes) the key that verifies a SendGrid account's delivery
     * events. Until it is set, MiComm refuses that account's event posts.
     */
    public ProviderAccount setEventWebhookKey(UUID clubId, UUID id, String verificationKey) {
        ProviderAccount account = providerAccountRepository.findById(id)
                .filter(a -> clubId.equals(a.getClubId()))
                .orElseThrow(() -> new IllegalArgumentException("Provider account not found: " + id));
        if (!SENDGRID.equals(typeCode(account))) {
            throw new InvalidEventWebhookKeyException("Delivery events can only be set up for SendGrid accounts");
        }
        String key = verificationKey == null || verificationKey.isBlank()
                ? null : EventWebhookKeys.normalize(verificationKey);
        account.setConfigJson(EventWebhookKeys.write(objectMapper, account.getConfigJson(), key));
        return providerAccountRepository.save(account);
    }

    /** For email-service's webhook checks: the account without its secret, or empty if unknown. */
    public Optional<ProviderAccountInfoDto> info(UUID id) {
        return providerAccountRepository.findById(id).map(a -> new ProviderAccountInfoDto(a.getId(), a.getClubId(),
                typeCode(a), a.getStatus(), EventWebhookKeys.read(objectMapper, a.getConfigJson())));
    }

    private String typeCode(ProviderAccount account) {
        return providerTypeRepository.findById(account.getProviderTypeId()).map(ProviderType::getCode).orElse(null);
    }
}
