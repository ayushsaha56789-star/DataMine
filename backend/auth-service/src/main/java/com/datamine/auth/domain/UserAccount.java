package com.datamine.auth.domain;

import com.datamine.common.security.Permission;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;

/** A person who can sign in. Permissions are the union of the permissions of the user's roles. */
@Entity
@Table(name = "app_user")
public class UserAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Stored in lower case; sign-in is case-insensitive. */
    @Column(nullable = false, unique = true, length = 50)
    private String username;

    @Column(nullable = false, length = 100)
    private String passwordHash;

    @Column(nullable = false, length = 100)
    private String fullName;

    @Column(length = 254)
    private String email;

    @Column(nullable = false)
    private boolean enabled = true;

    /** UI preference: {@code dark | light | system}; null = UI default. */
    @Column(length = 10)
    private String theme;

    /** UI accent colour key; null = UI default. */
    @Column(length = 30)
    private String accent;

    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(
            name = "app_user_role",
            joinColumns = @JoinColumn(name = "user_id"),
            inverseJoinColumns = @JoinColumn(name = "role_id"))
    private Set<Role> roles = new HashSet<>();

    /**
     * Set while the password is one someone else chose (an administrator, or the built-in default): until the user
     * chooses their own, their tokens work only for changing it.
     */
    @Column(nullable = false)
    private boolean mustChangePassword;

    private Instant lastLoginAt;

    private Instant passwordChangedAt;

    /**
     * Raised by every change that tokens already issued must not outlive: roles, a role's permissions, the
     * password, disabling. Tokens carry the version they were made with, and the gateway refuses older ones.
     */
    @Column(nullable = false)
    private int tokenVersion;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    private Instant updatedAt;

    protected UserAccount() {}

    public UserAccount(String username, String passwordHash, String fullName, String email) {
        this.username = username;
        this.passwordHash = passwordHash;
        this.fullName = fullName;
        this.email = email;
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
        if (passwordChangedAt == null) passwordChangedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public Set<Permission> permissions() {
        Set<Permission> all = EnumSet.noneOf(Permission.class);
        roles.forEach(r -> all.addAll(r.getPermissions()));
        return all;
    }

    public boolean hasRole(String roleName) {
        return roles.stream().anyMatch(r -> r.getName().equals(roleName));
    }

    public void registerSuccessfulLogin(Instant now) {
        lastLoginAt = now;
    }

    /** A password the user chose themselves. */
    public void changePassword(String newHash, Instant now) {
        passwordHash = newHash;
        passwordChangedAt = now;
        mustChangePassword = false;
    }

    /** A password someone else chose (an administrator): the user must choose their own at the next sign-in. */
    public void setPasswordChosenByOthers(String newHash, Instant now) {
        passwordHash = newHash;
        passwordChangedAt = now;
        mustChangePassword = true;
    }

    /** The current password is not the user's own choice (the built-in default, or set by an administrator). */
    public void requirePasswordChange() {
        mustChangePassword = true;
    }

    public boolean isMustChangePassword() {
        return mustChangePassword;
    }

    /** Tokens issued until now stop working (at the gateway, within its cache time). */
    public void raiseTokenVersion() {
        tokenVersion++;
    }

    public int getTokenVersion() {
        return tokenVersion;
    }

    public void replaceRoles(Collection<Role> newRoles) {
        roles.clear();
        roles.addAll(newRoles);
    }

    public Long getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String fullName) {
        this.fullName = fullName;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getTheme() {
        return theme;
    }

    public void setTheme(String theme) {
        this.theme = theme;
    }

    public String getAccent() {
        return accent;
    }

    public void setAccent(String accent) {
        this.accent = accent;
    }

    public Set<Role> getRoles() {
        return roles;
    }

    public Instant getLastLoginAt() {
        return lastLoginAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
