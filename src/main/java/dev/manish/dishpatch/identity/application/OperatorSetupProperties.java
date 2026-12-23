package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * What the first-operator command creates (KAN-164). The password is never a setting: it is read
 * from {@code passwordFile}, such as a mounted secret, or typed at the prompt.
 *
 * @param email the new operator's email
 * @param name the name people read
 * @param passwordFile a file holding only the password, or {@code null} to be asked for it
 * @param force create the operator even when operators exist
 * @param role what the new operator may do, or {@code null} for the default: {@code ADMIN} for the
 *     first operator, who has to be able to do everything, and {@code SUPPORT} for any later one
 */
@Validated
@ConfigurationProperties("dishpatch.operator-setup")
public record OperatorSetupProperties(
    @NotBlank @Email String email,
    @NotBlank String name,
    Path passwordFile,
    @DefaultValue("false") boolean force,
    OperatorRole role) {}
