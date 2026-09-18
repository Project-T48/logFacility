package com.projectt48.logFacility.model;

import java.io.Serializable;

public record modelDbCredentials(String filePasswordHex, String userPassword) implements Serializable {}