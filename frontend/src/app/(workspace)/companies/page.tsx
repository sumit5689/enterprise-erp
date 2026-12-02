import { EntityManager } from "@/components/entity-manager";
export default function CompaniesPage(){return <EntityManager title="Companies" description="Create and manage the legal entities operating inside your tenant." endpoint="/api/v1/companies" canDelete fields={[
{name:"name",label:"Company name",required:true},{name:"legalName",label:"Legal name"},{name:"taxNumber",label:"Tax / GST number"},{name:"baseCurrency",label:"Base currency (ISO code)",required:true,placeholder:"INR"}
]} columns={[{key:"name",label:"Company"},{key:"legalName",label:"Legal name"},{key:"taxNumber",label:"Tax number"},{key:"baseCurrency",label:"Currency"},{key:"createdAt",label:"Created"}]}/>;}
