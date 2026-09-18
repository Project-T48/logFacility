package com.projectt48.logFacility.fonction;/*
 *
 */

import com.projectt48.logFacility.enums.enumLength;

import java.util.Random;

// TODO: Auto-generated Javadoc
public class fonctionIdUtil {

    public static String generate(enumLength enumLength) {
        String valeur = "ABCDEFGHIJKLMNOPQRSTUVWXYZazertyuiopqsdfghjklmwxcvbn0123456789";
        int nb = 5;
        StringBuilder salt = new StringBuilder();
        Random rnd = new Random();
        while (salt.length() < enumLength.getValue()) { // length of the random string.
            if (salt.length() == nb && enumLength.getValue() > nb + 1) {
                salt.append("-");
                nb = nb + 5;
            } else {
                salt.append(valeur.charAt((int) (rnd.nextFloat() * valeur.length())));
            }

        }
        return salt.toString();
    }
}
