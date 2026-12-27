package dev.nightshift.app.datagen;

import dev.nightshift.app.domain.TaxCode;
import dev.nightshift.app.files.ProductInput;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** 120 invented products in eight categories. */
final class Catalogue {

    private record Category(String name, TaxCode taxCode, String items) {}

    private static final List<Category> CATEGORIES = List.of(
            new Category(
                    "Grocery",
                    TaxCode.REDUCED,
                    "Basmati Rice,Penne Pasta,Olive Oil,Sea Salt,Black Pepper,Plain Flour,Oat Flakes,Red Lentils,"
                            + "Chickpeas,Tomato Passata,Peanut Butter,Honey,Strawberry Jam,Sunflower Seeds,Brown Sugar"),
            new Category(
                    "Beverages",
                    TaxCode.STANDARD,
                    "Orange Juice,Apple Juice,Sparkling Water,Still Water,Cola,Lemonade,Iced Tea,Green Tea,Black Tea,"
                            + "Ground Coffee,Espresso Beans,Hot Chocolate,Ginger Ale,Tonic Water,Elderflower Syrup"),
            new Category(
                    "Bakery",
                    TaxCode.REDUCED,
                    "Rye Bread,Wheat Bread,Baguette,Bagel,Croissant,Cinnamon Roll,Muffin,Pretzel,Ciabatta,Toast Bread,"
                            + "Apple Pie,Cheesecake,Brownie,Oat Cookie,Rusk"),
            new Category(
                    "Dairy",
                    TaxCode.REDUCED,
                    "Whole Milk,Skimmed Milk,Butter,Gouda,Cheddar,Mozzarella,Feta,Cream Cheese,Plain Yoghurt,"
                            + "Fruit Yoghurt,Kefir,Sour Cream,Whipping Cream,Cottage Cheese,Parmesan"),
            new Category(
                    "Household",
                    TaxCode.STANDARD,
                    "Dish Soap,Laundry Powder,Sponge Pack,Bin Bags,Paper Towels,Glass Cleaner,Floor Cleaner,"
                            + "Light Bulb,Batteries AA,Candles,Matches,Clothes Pegs,Baking Paper,Foil,Freezer Bags"),
            new Category(
                    "Cosmetics",
                    TaxCode.STANDARD,
                    "Shampoo,Conditioner,Shower Gel,Hand Soap,Toothpaste,Toothbrush,Hand Cream,Face Cream,Sun Lotion,"
                            + "Lip Balm,Deodorant,Cotton Pads,Razor,Shaving Foam,Nail File"),
            new Category(
                    "Stationery",
                    TaxCode.STANDARD,
                    "Notebook,Ballpoint Pen,Pencil Set,Eraser,Ruler,Stapler,Paper Clips,Sticky Notes,Highlighter,"
                            + "Envelopes,Glue Stick,Scissors,Folder,Calendar,Marker"),
            new Category(
                    "Books",
                    TaxCode.ZERO,
                    "City Guide,Cookbook,Crime Novel,Atlas,Picture Book,Poetry,Dictionary,Travel Stories,Biography,"
                            + "Garden Guide,Puzzle Book,Short Stories,History Book,Science Book,Fairy Tales"));

    private final List<ProductInput> products = new ArrayList<>();

    /** The same seed always gives the same prices. */
    Catalogue(long seed) {
        Random random = new Random(seed);
        for (Category category : CATEGORIES) {
            String prefix = category.name().substring(0, 3).toUpperCase(Locale.ROOT);
            String[] items = category.items().split(",");
            for (int i = 0; i < items.length; i++) {
                int costInCents = 40 + random.nextInt(1200);
                // Retail prices end in 9, for example 4.79.
                int priceInCents = costInCents * (130 + random.nextInt(60)) / 1000 * 10 + 9;
                products.add(new ProductInput(
                        prefix + "-" + number(i + 1),
                        items[i],
                        category.name(),
                        "SUP-" + number(1 + random.nextInt(12)),
                        BigDecimal.valueOf(costInCents, 2),
                        BigDecimal.valueOf(priceInCents, 2),
                        category.taxCode(),
                        20 + random.nextInt(4) * 10,
                        true));
            }
        }
    }

    int size() {
        return products.size();
    }

    ProductInput product(int index) {
        return products.get(index);
    }

    /**
     * The catalogue headquarters sends on a day. From the second day on, the last product is no longer listed and the
     * first one costs 10 cents more.
     */
    List<ProductInput> onDay(int day) {
        if (day == 0) {
            return products;
        }
        ProductInput first = products.getFirst();
        List<ProductInput> changed = new ArrayList<>(products.subList(0, products.size() - 1));
        changed.set(
                0,
                new ProductInput(
                        first.sku(),
                        first.name(),
                        first.category(),
                        first.supplierId(),
                        first.unitCost(),
                        first.retailPrice().add(new BigDecimal("0.10")),
                        first.taxCode(),
                        first.reorderPoint(),
                        first.active()));
        return changed;
    }

    private static String number(int value) {
        return String.format(Locale.ROOT, "%04d", value);
    }
}
