package com.eliascampos.usermanagement.auth;

public class EmailNotVerifiedException extends RuntimeException {

    public EmailNotVerifiedException() {
        super("E-mail nao verificado");
    }
}
