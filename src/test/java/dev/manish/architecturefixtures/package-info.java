/**
 * Deliberately small code samples, one package per scenario, that prove each architecture rule
 * accepts a legal module layout and rejects the violation it is written for. They sit outside the
 * application's base package so that Spring's component scan in other tests never picks them up.
 */
package dev.manish.architecturefixtures;
