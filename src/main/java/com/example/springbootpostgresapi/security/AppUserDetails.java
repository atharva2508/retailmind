package com.example.springbootpostgresapi.security;

import com.example.springbootpostgresapi.entity.User;
import lombok.Getter;
import org.springframework.security.core.authority.AuthorityUtils;

/** The signed-in user, plus what decides whether a token still counts. */
@Getter
public class AppUserDetails extends org.springframework.security.core.userdetails.User {

    private final int tokenVersion;
    private final boolean mustChangePassword;

    public AppUserDetails(User user) {
        super(user.getUsername(), user.getPassword(), AuthorityUtils.createAuthorityList(user.getRole()));
        this.tokenVersion = user.getTokenVersion();
        this.mustChangePassword = user.isMustChangePassword();
    }
}
