package org.chunkjs.reflection;

//? if forge {
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;
//?}
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

public class ReflectionHelper {

    /**
     * Find a declared field by name, remapping the name to SRG on Forge where
     * Minecraft classes still use SRG field names at runtime.
     */
    private static Field findDeclaredField(Class<?> clazz, String fieldName) throws NoSuchFieldException {
//? if forge {
        return ObfuscationReflectionHelper.findField(clazz, fieldName);
//?} else {
        /*return clazz.getDeclaredField(fieldName);
*///?}
    }

    public static Field findField(Class<?> clazz, String fieldName) {
        try {
            Field field = findDeclaredField(clazz, fieldName);
            field.setAccessible(true);
            return field;
        } catch (Exception e) {
            throw new RuntimeException(
                "Failed to find field '" + fieldName + "' in " + clazz.getName(), e);
        }
    }

    public static Field findFieldInHierarchy(Class<?> clazz, String fieldName) {
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            try {
                Field field = findDeclaredField(current, fieldName);
                field.setAccessible(true);
                return field;
            } catch (Exception ignored) {
            }
            current = current.getSuperclass();
        }
        return null;
    }

    /**
     * Find a declared method by name and exact parameter types, walking the
     * class hierarchy. On Forge the name is remapped to SRG before lookup.
     * Returns {@code null} when no such method exists.
     */
    public static Method findMethod(Class<?> clazz, String methodName, Class<?>... params) {
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            try {
//? if forge {
                Method method = ObfuscationReflectionHelper.findMethod(current, methodName, params);
//?} else {
                /*Method method = current.getDeclaredMethod(methodName, params);
*///?}
                method.setAccessible(true);
                return method;
            } catch (Exception ignored) {
            }
            current = current.getSuperclass();
        }
        return null;
    }

    public static Field findFieldByType(Class<?> clazz, Class<?> fieldType) {
        return findFieldByType(clazz, fieldType, null);
    }

    public static Field findFieldByType(Class<?> clazz, Class<?> fieldType, Class<?> genericHint) {
        Field best = null;
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            for (Field field : current.getDeclaredFields()) {
                if (!fieldType.isAssignableFrom(field.getType())) continue;

                if (genericHint != null && genericHintMatch(field, genericHint)) {
                    field.setAccessible(true);
                    return field;
                }
                if (best == null) {
                    best = field;
                }
            }
            current = current.getSuperclass();
        }
        if (best != null) {
            best.setAccessible(true);
        }
        return best;
    }

    /**
     * Find a field whose type name (simple or canonical) contains any of the
     * given keywords. Walks the full class hierarchy.
     */
    public static Field findFieldByTypeKeyword(Class<?> clazz, String... keywords) {
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            for (Field field : current.getDeclaredFields()) {
                String typeName = field.getType().getSimpleName();
                String fullName = field.getType().getName();
                for (String kw : keywords) {
                    if (typeName.contains(kw) || fullName.contains(kw)) {
                        field.setAccessible(true);
                        return field;
                    }
                }
            }
            current = current.getSuperclass();
        }
        return null;
    }

    /**
     * Dump all declared fields of a class hierarchy to a list of strings.
     */
    public static List<String> dumpFields(Class<?> clazz) {
        List<String> lines = new ArrayList<>();
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            lines.add("--- " + current.getName() + " ---");
            for (Field f : current.getDeclaredFields()) {
                String gen = "";
                Type gt = f.getGenericType();
                if (gt instanceof ParameterizedType pt) {
                    String[] parts = new String[pt.getActualTypeArguments().length];
                    for (int i = 0; i < parts.length; i++) {
                        Type a = pt.getActualTypeArguments()[i];
                        parts[i] = a instanceof Class<?> c ? c.getSimpleName() : a.getTypeName();
                    }
                    gen = "<" + String.join(", ", parts) + ">";
                }
                lines.add("  " + f.getType().getSimpleName() + gen + " " + f.getName());
            }
            current = current.getSuperclass();
        }
        return lines;
    }

    private static boolean genericHintMatch(Field field, Class<?> hint) {
        Type genericType = field.getGenericType();
        if (genericType instanceof ParameterizedType pt) {
            for (Type typeArg : pt.getActualTypeArguments()) {
                if (typeArg instanceof Class<?> c && hint.isAssignableFrom(c)) {
                    return true;
                }
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    public static <T> T getFieldValue(Field field, Object instance) {
        try {
            return (T) field.get(instance);
        } catch (Exception e) {
            return null;
        }
    }
}
