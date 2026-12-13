package com.eliascampos.usermanagement.auth;

/** Codigo TOTP invalido ou desafio de 2FA expirado/adulterado. */
public class InvalidTwoFactorException extends RuntimeException {

    public InvalidTwoFactorException() {
        super("Codigo de verificacao invalido");
    }
}
