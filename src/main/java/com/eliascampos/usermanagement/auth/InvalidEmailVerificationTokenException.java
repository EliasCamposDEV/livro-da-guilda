package com.eliascampos.usermanagement.auth;

public class InvalidEmailVerificationTokenException extends RuntimeException {

    public InvalidEmailVerificationTokenException() {
        super("Token de verificacao de e-mail invalido ou expirado");
    }
}
