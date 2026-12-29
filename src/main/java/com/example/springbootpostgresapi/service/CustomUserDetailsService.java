package com.example.springbootpostgresapi.service;

import com.example.springbootpostgresapi.entity.User;
import com.example.springbootpostgresapi.repository.UserRepository;
import com.example.springbootpostgresapi.security.AppUserDetails;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CustomUserDetailsService implements UserDetailsService {

    private final UserRepository userRepository;

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        User user = userRepository.findByUsername(AuthService.normalize(username))
                .filter(User::isActive) // deleted: no login, and tokens they still hold stop working
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));

        return new AppUserDetails(user);
    }
}
