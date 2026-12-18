package org.sentinel.authservice.service;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;
import org.sentinel.authservice.exception.UserNotFoundException;
import org.sentinel.authservice.model.User;
import org.sentinel.authservice.repository.UserRepository;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;


@Service
@RequiredArgsConstructor
public class CustomUserDetailsService implements UserDetailsService {

    private final UserRepository userRepository;

    /**
     * Must throw UsernameNotFoundException: Spring Security's DaoAuthenticationProvider
     * converts it to a generic BadCredentialsException, so "no such user" and "wrong
     * password" look identical to the caller. A custom exception here bypasses that.
     */
    @Override
    public UserDetails loadUserByUsername(@NonNull String email) throws UsernameNotFoundException {
        User user = userRepository
                .findByEmail(email)
                .orElseThrow(() -> new UsernameNotFoundException("Bad credentials"));

        return new CustomUserDetails(user);
    }
}