package com.asjadusmani.hisaabdhara.auth;

import java.util.UUID;

public record Actor(UUID id, UUID deviceId, boolean locked) {}
