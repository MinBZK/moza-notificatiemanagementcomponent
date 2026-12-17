package nl.rijksoverheid.moz.nmc.controller;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ext.ParamConverter;
import jakarta.ws.rs.ext.ParamConverterProvider;
import jakarta.ws.rs.ext.Provider;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;

/**
 * Beantwoordt een parameter die geen geheel getal is met 400. Zonder deze omzetter geeft Quarkus REST
 * 404 bij een query-parameter die het niet kan omzetten, alsof het pad niet bestaat; het contract en de
 * API Design Rules (/core/error-handling/invalid-input) vragen 400.
 */
@Provider
public class GeheelGetalParameter implements ParamConverterProvider {

    @Override
    @SuppressWarnings("unchecked")
    public <T> ParamConverter<T> getConverter(Class<T> rawType, Type genericType, Annotation[] annotations) {
        return rawType == Integer.class ? (ParamConverter<T>) new Omzetter() : null;
    }

    private static final class Omzetter implements ParamConverter<Integer> {

        @Override
        public Integer fromString(String waarde) {
            if (waarde == null) {
                return null;
            }

            try {
                return Integer.valueOf(waarde);
            } catch (NumberFormatException e) {
                // The value itself stays out of the answer: it is caller input.
                throw new BadRequestException("De parameter is geen geheel getal van 32 bits");
            }
        }

        @Override
        public String toString(Integer waarde) {
            return String.valueOf(waarde);
        }
    }
}
