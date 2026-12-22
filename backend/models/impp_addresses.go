package models

import "mycorrhizal/contactmodel"

// EffectiveImppAddresses returns the Card-specific instant-messaging rows a
// save would store: the persisted Card rows are kept whole when their flat
// projection still matches the flat Contacts.IMPPs entry at the same position,
// and flat-only rows (CSV imports) are lifted through buildImpp. This is the
// row-aware counterpart to Contacts.IMPPs, which has no username field and
// therefore cannot represent username-only handles (issue #3942).
func EffectiveImppAddresses(c *Contact) []contactmodel.OnlineService {
	if c == nil {
		return nil
	}
	return mergeProjectedArray(c.Card.ImppAddresses, buildImpp(c), projectImpp)
}

// SetImppAddresses stores full online-service rows on c.Card.ImppAddresses and
// mirrors their flat projection into c.IMPPs in the same order. It deliberately
// does not set cardSetDirectly: the other flat fields still have to go through
// BeforeSave's merge-on-save rule (issue #3942).
func SetImppAddresses(c *Contact, rows []contactmodel.OnlineService) {
	if c == nil {
		return
	}
	c.Card.ImppAddresses = rows
	if rows == nil {
		c.IMPPs = nil
		return
	}
	impps := make([]ContactIMPP, len(rows))
	for i, row := range rows {
		impps[i] = projectImpp(row)
	}
	c.IMPPs = impps
}
